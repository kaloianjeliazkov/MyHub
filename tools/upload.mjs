// Uploads one APK and rewrites myhub/index.html (the page Obtainium watches).
import { put, list, del } from '@vercel/blob';
import fs from 'node:fs';

const [apkPath, version] = process.argv.slice(2);
const apk = await put(`myhub/MyHub-${version}.apk`, fs.readFileSync(apkPath), {
  access: 'public',
  addRandomSuffix: false,
  allowOverwrite: true,
  contentType: 'application/vnd.android.package-archive',
});

const { blobs } = await list({ prefix: 'myhub/MyHub-' });
const all = blobs
  .filter((b) => b.pathname.endsWith('.apk'))
  .sort((a, b) => new Date(b.uploadedAt) - new Date(a.uploadedAt));
// Keep only the newest 3 APKs (~20 MB each) so the free 1 GB Blob storage never fills up.
// Deleting is free on Vercel Blob.
const KEEP = 3;
const items = all.slice(0, KEEP);
const old = all.slice(KEEP).map((b) => b.url);
if (old.length) {
  await del(old);
  console.log(`Deleted ${old.length} old APK(s)`);
}
const rows = items
  .map((b) => `<li><a href="${b.url}">${b.pathname.split('/').pop()}</a> <small>${new Date(b.uploadedAt).toISOString().slice(0, 16).replace('T', ' ')}</small></li>`)
  .join('\n');
const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>MyHub releases</title>
<style>body{font:16px/1.5 system-ui,sans-serif;max-width:640px;margin:40px auto;padding:0 16px}li{margin:8px 0}small{color:#777}</style>
</head><body><h1>MyHub</h1><p>Newest first. Add this page in Obtainium to get updates.</p><ul>
${rows}
</ul></body></html>`;
const page = await put('myhub/index.html', html, {
  access: 'public',
  addRandomSuffix: false,
  allowOverwrite: true,
  contentType: 'text/html; charset=utf-8',
  cacheControlMaxAge: 60,
});
console.log('APK  ' + apk.url);
console.log('PAGE ' + page.url);
