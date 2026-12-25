// Read only public app metadata using the current page's origin and CSP.
(key => {
  const output = {};
  window[key] = output;
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 2800);
  const local = (path, base) => {
    if (typeof path !== 'string' || !path.trim()) return null;
    try {
      const url = new URL(path, base);
      if (url.origin === location.origin && !url.username && !url.password) return url.href;
    } catch {}
    return null;
  };
  async function read(url, limit) {
    const response = await fetch(url, {mode:'same-origin', redirect:'error', signal:controller.signal});
    if (!response.ok || !response.body) throw Error();
    const reader = response.body.getReader(), chunks = [];
    let size = 0;
    while (true) {
      const {done,value} = await reader.read();
      if (done) break;
      if ((size += value.length) > limit) { await reader.cancel(); throw Error(); }
      chunks.push(value);
    }
    return new Blob(chunks, {type:response.headers.get('Content-Type') || ''});
  }
  (async () => {
    const href = local(document.querySelector('link[rel~="manifest"]')?.href, location.href);
    if (!href) return;
    const manifest = JSON.parse(await (await read(href, 262144)).text());
    output.start = local(manifest.start_url, href);
    output.scope = local(manifest.scope, href);
    const name = manifest.short_name || manifest.name;
    if (typeof name === 'string') output.name = name.slice(0, 100);
    if (!Array.isArray(manifest.icons)) return;
    const icons = manifest.icons.filter(i => local(i?.src, href));
    const icon = icons.find(i => /(?:192|256|512)x/.test(i.sizes)) || icons[0];
    if (!icon) return;
    const file = await read(local(icon.src, href), 1048576);
    const bitmap = await createImageBitmap(file, {resizeWidth:192, resizeHeight:192});
    const canvas = document.createElement('canvas');
    canvas.width = canvas.height = 192;
    canvas.getContext('2d').drawImage(bitmap, 0, 0);
    bitmap.close();
    output.icon = canvas.toDataURL().split(',')[1];
  })().catch(() => {}).finally(() => { clearTimeout(timeout); output.done = true; });
})
