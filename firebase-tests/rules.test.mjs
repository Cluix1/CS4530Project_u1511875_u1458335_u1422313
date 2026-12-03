import { before, after, beforeEach, test } from 'node:test';
import { readFile } from 'node:fs/promises';
import { assertFails, assertSucceeds, initializeTestEnvironment } from '@firebase/rules-unit-testing';
import firebase from 'firebase/compat/app';
import 'firebase/compat/firestore';
import 'firebase/compat/storage';

let env;
const drawingId = 'ABCDEFGHIJKLMNOPQRST';
const path = `drawings/alice/${drawingId}/image.png`;
const shareId = `${drawingId}_bob@example.com`;
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jZ1sAAAAASUVORK5CYII=', 'base64');
const account = (uid, email = `${uid}@example.com`) => env.authenticatedContext(uid, { email });
const timestamp = () => firebase.firestore.FieldValue.serverTimestamp();
const drawing = () => ({ userId: 'alice', ownerEmail: 'alice@example.com', title: 'Mountains',
  imageUrl: 'https://example.com/image.png', storagePath: path, timestamp: timestamp() });
const share = () => ({ drawingId, senderId: 'alice', senderEmail: 'alice@example.com',
  receiverEmail: 'bob@example.com', title: 'Mountains', imageUrl: 'https://example.com/image.png',
  storagePath: path, timestamp: timestamp() });
const originalRef = ctx => ctx.firestore().doc(`user_drawings/${drawingId}`);
const shareRef = ctx => ctx.firestore().doc(`shared_drawings/${shareId}`);
const imageRef = ctx => ctx.storage().ref(path);

before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-drawing-app',
    firestore: { host: '127.0.0.1', port: 8080,
      rules: await readFile(new URL('../firestore.rules', import.meta.url), 'utf8') },
    storage: { host: '127.0.0.1', port: 9199,
      rules: await readFile(new URL('../storage.rules', import.meta.url), 'utf8') }
  });
});
after(async () => { await env?.cleanup(); });
beforeEach(async () => {
  await env.clearFirestore();
  // clearStorage() in the test SDK only clears items at the bucket root.
  // Our images are nested, so also traverse prefixes for proper test isolation.
  await env.withSecurityRulesDisabled(async context => {
    const clearPrefix = async reference => {
      const { items, prefixes } = await reference.listAll();
      await Promise.all([...items.map(item => item.delete()), ...prefixes.map(clearPrefix)]);
    };
    await clearPrefix(context.storage().ref());
  });
});

test('only the owner can create and query their cloud drawings', async () => {
  const alice = account('alice');
  const bob = account('bob');
  await assertSucceeds(originalRef(alice).set(drawing()));
  await assertSucceeds(alice.firestore().collection('user_drawings').where('userId', '==', 'alice').get());
  await assertFails(originalRef(bob).get());
  await assertFails(bob.firestore().collection('user_drawings').get());
  await assertFails(originalRef(bob).set(drawing()));
  await assertFails(originalRef(env.unauthenticatedContext()).get());
});

test('drawing owner, image path and snapshot contents cannot be overwritten', async () => {
  const alice = account('alice');
  await assertFails(originalRef(alice).set({ ...drawing(), userId: 'bob' }));
  await assertFails(originalRef(alice).set({ ...drawing(), storagePath: 'drawings/bob/stolen.png' }));
  await assertSucceeds(originalRef(alice).set(drawing()));
  await assertFails(originalRef(alice).update({ title: 'Replaced' }));
  await assertFails(originalRef(account('bob')).delete());
});

test('sharing permits sender and recipient queries but denies other users', async () => {
  const alice = account('alice');
  const bob = account('bob', 'Bob@Example.com');
  await originalRef(alice).set(drawing());
  await assertSucceeds(shareRef(alice).set(share()));
  await assertSucceeds(shareRef(alice).set(share())); // Re-sharing uses the same document.
  await assertSucceeds(bob.firestore().collection('shared_drawings').where('receiverEmail', '==', 'bob@example.com').get());
  await assertSucceeds(alice.firestore().collection('shared_drawings').where('senderId', '==', 'alice').get());
  await assertFails(shareRef(account('charlie')).get());
  await assertFails(originalRef(bob).get());
  await assertFails(shareRef(bob).delete());
});

test('recipients cannot forward originals, forge metadata or alter grants', async () => {
  const alice = account('alice');
  const bob = account('bob');
  await originalRef(alice).set(drawing());
  await assertFails(shareRef(alice).set({ ...share(), imageUrl: 'https://evil.example/image.png' }));
  await assertFails(shareRef(alice).set({ ...share(), storagePath: 'drawings/bob/stolen/image.png' }));
  await assertFails(shareRef(bob).set({ ...share(), senderId: 'bob', senderEmail: 'bob@example.com' }));
  await assertFails(alice.firestore().doc('shared_drawings/arbitrary-id').set(share()));
  await assertSucceeds(shareRef(alice).set(share()));
  await assertFails(shareRef(bob).update({ receiverEmail: 'charlie@example.com' }));
});

test('private Storage image access is granted by sharing and revoked by unsharing', async () => {
  const alice = account('alice');
  const bob = account('bob', 'Bob@Example.com');
  await assertSucceeds(imageRef(alice).put(png, { contentType: 'image/png' }));
  await originalRef(alice).set(drawing());
  await assertSucceeds(imageRef(alice).getMetadata());
  await assertFails(imageRef(bob).getMetadata());
  await assertFails(imageRef(env.unauthenticatedContext()).getMetadata());
  await shareRef(alice).set(share());
  await assertSucceeds(imageRef(bob).getMetadata());
  await assertFails(imageRef(account('charlie')).getMetadata());
  await assertSucceeds(shareRef(alice).delete());
  await assertFails(imageRef(bob).getMetadata());
  await assertSucceeds(imageRef(alice).getMetadata());
});

test('Storage denies other users writes, overwrites and non-PNG uploads', async () => {
  const alice = account('alice');
  const bob = account('bob');
  await assertFails(imageRef(bob).put(png, { contentType: 'image/png' }));
  await assertFails(imageRef(alice).put(png, { contentType: 'text/plain' }));
  await assertSucceeds(imageRef(alice).put(png, { contentType: 'image/png' }));
  await assertFails(imageRef(alice).put(png, { contentType: 'image/png' }));
  await assertFails(imageRef(bob).delete());
  await assertSucceeds(imageRef(alice).delete());
});

test('Storage denies uploads exceeding the app limit', async () => {
  await assertFails(imageRef(account('alice')).put(new Uint8Array(10 * 1024 * 1024 + 1), { contentType: 'image/png' }));
});

test('deleting the original also revokes recipient Storage access', async () => {
  const alice = account('alice');
  const bob = account('bob');
  await imageRef(alice).put(png, { contentType: 'image/png' });
  await originalRef(alice).set(drawing());
  await shareRef(alice).set(share());
  await assertSucceeds(imageRef(bob).getMetadata());
  await assertSucceeds(originalRef(alice).delete());
  await assertFails(imageRef(bob).getMetadata());
});
