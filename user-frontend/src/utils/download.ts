/** Prefer RFC 5987 names; Spring sends both filename and filename* for Chinese. */
export function downloadFilename(disposition: string, fallback: string): string {
  const extended = /(?:^|;)\s*filename\*\s*=\s*(?:"([^"]*)"|([^;]*))/i.exec(disposition)
  const encoded = extended && /^UTF-8'[^']*'(.*)$/i.exec((extended[1] ?? extended[2] ?? '').trim())
  let filename = ''
  if (encoded) { try { filename = decodeURIComponent(encoded[1]) } catch { /* Try plain filename below. */ } }
  if (!filename) {
    const plain = /(?:^|;)\s*filename\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^;]*))/i.exec(disposition)
    filename = plain ? (plain[1] ?? plain[2] ?? '').replace(/\\(["\\])/g, '$1').trim() : ''
  }
  filename = filename.split(/[\\/]/).pop()?.replace(/[\x00-\x1f\x7f]/g, '').trim() || ''
  return filename && filename !== '.' && filename !== '..' ? filename : fallback
}

export function saveBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  anchor.style.display = 'none'
  document.body.append(anchor)
  anchor.click()
  // Chromium may begin reading the blob after the click handler has returned.
  setTimeout(() => { anchor.remove(); URL.revokeObjectURL(url) }, 60_000)
}
