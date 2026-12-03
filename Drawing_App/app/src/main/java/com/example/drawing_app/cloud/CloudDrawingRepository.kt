package com.example.drawing_app.cloud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.drawing_app.auth.Account
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.IOException

interface CloudDrawingRepository {
    fun watch(account: Account, category: CloudCategory): Flow<List<CloudDrawing>>
    suspend fun upload(account: Account, bitmap: Bitmap, title: String, progress: (Int) -> Unit)
    suspend fun share(account: Account, drawing: CloudDrawing, receiverEmail: String)
    suspend fun unshare(account: Account, drawing: CloudDrawing)
    suspend fun download(account: Account, drawing: CloudDrawing, thumbnail: Boolean): Bitmap
}

class FirebaseCloudDrawingRepository(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val storage: FirebaseStorage = FirebaseStorage.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) : CloudDrawingRepository {
    override fun watch(account: Account, category: CloudCategory): Flow<List<CloudDrawing>> = callbackFlow {
        val query = when (category) {
            CloudCategory.OWN -> db.collection("user_drawings").whereEqualTo("userId", account.uid)
            CloudCategory.SENT -> db.collection("shared_drawings").whereEqualTo("senderId", account.uid)
            CloudCategory.RECEIVED -> db.collection("shared_drawings")
                .whereEqualTo("receiverEmail", normalizedEmail(account.email))
        }
        val listener = query.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) close(error)
            // Wait for a server result rather than showing potentially stale disk-cached grants.
            else if (snapshot != null && !snapshot.metadata.isFromCache) {
                trySend(snapshot.documents.mapNotNull { it.toDrawing(category) }
                    .sortedByDescending { it.timestamp })
            }
        }
        awaitClose { listener.remove() }
    }

    override suspend fun upload(account: Account, bitmap: Bitmap, title: String, progress: (Int) -> Unit) {
        requireSession(account)
        require(title.trim().length in 1..100) { "Enter a title of 1–100 characters." }
        val document = db.collection("user_drawings").document()
        val path = "drawings/${account.uid}/${document.id}/image.png"
        val reference = storage.reference.child(path)
        val bytes = withContext(Dispatchers.Default) { encodeDrawing(bitmap) }
        val task = reference.putBytes(bytes, StorageMetadata.Builder().setContentType("image/png").build())
        val listener = com.google.firebase.storage.OnProgressListener<com.google.firebase.storage.UploadTask.TaskSnapshot> {
            progress(if (it.totalByteCount > 0) (it.bytesTransferred * 100 / it.totalByteCount).toInt() else 0)
        }
        task.addOnProgressListener(listener)
        var uploaded = false
        var writingMetadata = false
        try {
            task.await()
            uploaded = true
            requireSession(account)
            val imageUrl = reference.downloadUrl.await().toString()
            requireSession(account)
            writingMetadata = true
            document.set(mapOf(
                "userId" to account.uid,
                "ownerEmail" to normalizedEmail(account.email),
                "title" to title.trim(),
                "imageUrl" to imageUrl,
                "storagePath" to path,
                "timestamp" to FieldValue.serverTimestamp()
            )).await()
        } catch (e: Exception) {
            task.cancel()
            // A cancelled Firestore Task may still commit. Don't remove its image in that case.
            if (uploaded && !(e is CancellationException && writingMetadata)) {
                withContext(NonCancellable) {
                    try { withTimeout(5_000) { reference.delete().await() } }
                    catch (_: Exception) { /* Best effort cleanup. */ }
                }
            }
            throw e
        } finally {
            task.removeOnProgressListener(listener)
        }
    }

    override suspend fun share(account: Account, drawing: CloudDrawing, receiverEmail: String) {
        requireSession(account)
        require(drawing.ownerId == account.uid) { "Only the owner can share this drawing." }
        recipientError(receiverEmail, account.email)?.let { throw IllegalArgumentException(it) }
        val email = normalizedEmail(receiverEmail)
        // Stable IDs make sharing twice with the same person idempotent.
        db.collection("shared_drawings").document(shareDocumentId(drawing.drawingId, email)).set(mapOf(
            "drawingId" to drawing.drawingId,
            "senderId" to account.uid,
            "senderEmail" to normalizedEmail(account.email),
            "receiverEmail" to email,
            "title" to drawing.title,
            "imageUrl" to drawing.imageUrl,
            "storagePath" to drawing.storagePath,
            "timestamp" to FieldValue.serverTimestamp()
        )).await()
    }

    override suspend fun unshare(account: Account, drawing: CloudDrawing) {
        requireSession(account)
        require(drawing.ownerId == account.uid && drawing.receiverEmail != null) {
            "Only the sender can unshare this drawing."
        }
        db.collection("shared_drawings").document(drawing.id).delete().await()
    }

    override suspend fun download(account: Account, drawing: CloudDrawing, thumbnail: Boolean): Bitmap {
        requireSession(account)
        // SDK downloads enforce Storage rules even though metadata also contains a download URL.
        val bytes = storage.reference.child(drawing.storagePath).getBytes(MAX_IMAGE_BYTES).await()
        requireSession(account)
        return withContext(Dispatchers.Default) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth !in 1..MAX_DIMENSION || bounds.outHeight !in 1..MAX_DIMENSION) {
                throw IOException("This image is invalid or too large to open.")
            }
            val options = BitmapFactory.Options().apply { inSampleSize = 1 }
            if (thumbnail) {
                while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 512) {
                    options.inSampleSize *= 2
                }
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: throw IOException("Could not decode this drawing.")
        }
    }

    private fun requireSession(account: Account) {
        check(auth.currentUser?.uid == account.uid) { "Sign in again to use cloud drawings." }
    }

    companion object {
        const val MAX_IMAGE_BYTES = 10L * 1024 * 1024
        const val MAX_DIMENSION = 1600
    }
}

private fun encodeDrawing(bitmap: Bitmap): ByteArray {
    val scale = minOf(1f, FirebaseCloudDrawingRepository.MAX_DIMENSION.toFloat() / maxOf(bitmap.width, bitmap.height))
    val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bitmap,
        (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
    else bitmap
    try {
        val bytes = ByteArrayOutputStream().use { stream ->
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw IOException("Could not encode drawing.")
            stream.toByteArray()
        }
        require(bytes.size <= FirebaseCloudDrawingRepository.MAX_IMAGE_BYTES) { "This drawing is too large to upload." }
        return bytes
    } finally {
        if (scaled !== bitmap) scaled.recycle()
    }
}

private fun DocumentSnapshot.toDrawing(category: CloudCategory): CloudDrawing? {
    val shared = category != CloudCategory.OWN
    val ownerId = getString(if (shared) "senderId" else "userId") ?: return null
    val drawingId = if (shared) getString("drawingId") ?: return null else id
    val path = getString("storagePath") ?: return null
    if (path != "drawings/$ownerId/$drawingId/image.png") return null
    return CloudDrawing(id, drawingId, ownerId,
        getString(if (shared) "senderEmail" else "ownerEmail").orEmpty(),
        getString("title") ?: "Untitled drawing", getString("imageUrl").orEmpty(), path,
        getTimestamp("timestamp")?.toDate()?.time ?: 0L, if (shared) getString("receiverEmail") else null)
}
