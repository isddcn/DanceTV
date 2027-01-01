'use strict';
// Resize version icons before sending; canvas preserves their alpha channel.
for (const input of document.querySelectorAll('input[name="version_png"],input[name="unknown_version_png"]')) {
  const form = input.form;
  if (!form) continue;
  let sending = false;
  let processed = false;
  input.addEventListener('change', () => { processed = false; });
  form.addEventListener('submit', async event => {
    if (processed || !input.files || input.files.length === 0) return;
    event.preventDefault();
    if (sending) return;
    sending = true;
    const submitter = event.submitter;
    if (submitter) submitter.disabled = true;
    let url;
    try {
      const file = input.files[0];
      if (!['image/png', 'image/webp'].includes(file.type) && !/\.(png|webp)$/i.test(file.name)) throw new Error('请选择 PNG 或 WebP 图片。');
      url = URL.createObjectURL(file);
      const image = new Image();
      await new Promise((resolve, reject) => { image.onload = resolve; image.onerror = () => reject(new Error('无法读取图片，请检查文件。')); image.src = url; });
      const w = image.naturalWidth, h = image.naturalHeight;
      if (!w || !h || w > 20000 || h > 20000 || w * h > 80000000) throw new Error('图片像素过大，请先缩小后再上传。');
      const kind = form.querySelector('[name="version_image_type"]')?.value || 'auto';
      const wide = kind === 'wide' || (kind === 'auto' && w >= 2 * h);
      if (kind === 'auto') form.querySelector('[name=version_image_type]').value = wide ? 'wide' : 'compact';
      const maxW = wide ? 800 : 256, maxH = wide ? 236 : 256;
      const factor = Math.min(1, maxW / w, maxH / h);
      if (factor < 1 || file.type !== 'image/png' || file.size > 2 * 1024 * 1024) {
        const canvas = document.createElement('canvas');
        canvas.width = Math.max(1, Math.floor(w * factor));
        canvas.height = Math.max(1, Math.floor(h * factor));
        const ctx = canvas.getContext('2d');
        if (!ctx) throw new Error('当前浏览器无法处理图片。');
        ctx.drawImage(image, 0, 0, canvas.width, canvas.height);
        const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/png'));
        if (!blob || blob.type !== 'image/png' || blob.size > 2 * 1024 * 1024) throw new Error('转换后的 PNG 超过 2 MB，请换一张图片。');
        const transfer = new DataTransfer();
        transfer.items.add(new File([blob], file.name.replace(/\.[^.]+$/, '') + '.png', {type:'image/png'}));
        input.files = transfer.files;
      }
      processed = true;
      if (submitter) submitter.disabled = false;
      form.requestSubmit(submitter || undefined);
    } catch (error) {
      alert(error && error.message ? error.message : '图片处理失败，请更换图片或浏览器。');
      if (submitter) submitter.disabled = false;
    } finally {
      if (url) URL.revokeObjectURL(url);
      sending = false;
    }
  });
}
