// Plain text shown as a book. Positions are kept as CFIs into what is made here, so how a file is cut into
// sections and paragraphs must stay as it is, or places and highlights saved in text files would move.
const LIMIT = 30000
const NUMBER = '(?:\\d{1,3}|[ivxlc]{1,7}|the\\s+\\S+|(?:twenty|thirty|forty|fifty)?-?(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|(?:thir|four|fif|six|seven|eigh|nine)teen|twenty|thirty|forty|fifty|first|second|third|last))'
const HEAD = new RegExp('^\\s*(?:(?:chapter|part|book|volume|letter|kapitel|teil|chapitre|partie|cap[ií]tulo|parte|capitolo|hoofdstuk|глава|часть)\\s+(?:' + NUMBER + '(?=$|[\\s.:,;—–-])[^]{0,70}|\\S+)'
  + '|(?:prologue|epilogue|introduction|preface|foreword|afterword|appendix|prolog|epilog|vorwort|prólogo|epílogo)(?=$|[\\s.:—–-])[^]{0,40}|[IVXLC]{1,7}\\.?|第.{1,8}[章回节節][^]{0,40})\\s*$', 'iu')

const decode = (buf) => {
  const b = new Uint8Array(buf)
  if (b[0] === 0xff && b[1] === 0xfe) return new TextDecoder('utf-16le').decode(buf)
  if (b[0] === 0xfe && b[1] === 0xff) return new TextDecoder('utf-16be').decode(buf)
  try { return new TextDecoder('utf-8', { fatal: true }).decode(buf) } catch (e) { return new TextDecoder('windows-1252').decode(buf) }
}
const esc = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\ufffe\uffff]/g, '')

/** Paragraphs are parted by empty lines when the file has them, and are single lines otherwise. */
const paragraphs = (text) => {
  const lines = text.replace(/\r\n?/g, '\n').replace(/\f/g, '\n\n').split('\n')
  const filled = lines.filter((l) => l.trim())
  const parted = lines.length - filled.length > filled.length / 25 && filled.reduce((a, l) => a + l.length, 0) / (filled.length || 1) < 110
  if (!parted) return filled.map((l) => l.trim())
  const out = []
  let now = []
  const flush = () => { if (now.length) out.push(now); now = [] }
  for (const l of lines) l.trim() ? now.push(l) : flush()
  flush()
  // Verse and lists keep their lines: short ones, or ones set in from the left.
  return out.map((p) => p.length > 1 && (p.every((l) => l.length < 50) || p.every((l) => /^\s{2,}/.test(l))) ? p.map((l) => l.trim()).join('\n') : p.map((l) => l.trim()).join(' '))
}

export const makeText = async (file, title) => {
  const parts = []
  let part = null
  const start = (label, named) => { part = { label, named, body: [], size: 0 }; parts.push(part) }
  for (const p of paragraphs(decode(await file.arrayBuffer()))) {
    const head = p.length < 90 && HEAD.test(p)
    // Lines of a table of contents look like headings too, so an empty section takes the next one in.
    // A title or a few words before the first chapter stay on its first page.
    if (head && part && !part.named && part.size < 200) { part.label = p; part.named = true }
    else if (head && !(part?.named && part.size < 200)) start(p, true)
    else if (!part) start(title, false)
    else if (part.size > LIMIT) start(part.label, false)
    part.body.push(head ? `<h2>${esc(p).replace(/\n/g, '<br/>')}</h2>` : `<p>${esc(p).replace(/\n/g, '<br/>')}</p>`)
    part.size += p.length
  }
  if (!parts.length) start(title, false)
  const sections = parts.map((p, id) => {
    const str = `<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>${esc(p.label)}</title><style>p{margin:0;text-indent:1.3em}h2{text-align:center;margin:1.5em 0}</style></head><body>${p.body.join('')}</body></html>`
    let url
    return {
      id, size: p.size || 1, linear: 'yes',
      load: () => (url ??= URL.createObjectURL(new Blob([str], { type: 'application/xhtml+xml' }))),
      unload: () => { if (url) URL.revokeObjectURL(url); url = undefined },
      createDocument: () => new DOMParser().parseFromString(str, 'application/xhtml+xml'),
    }
  })
  const named = parts.some((p) => p.named)
  return {
    metadata: { title }, sections,
    toc: parts.map((p, i) => ({ label: named ? p.label : `Part ${i + 1}`, href: String(i), keep: !named || p.named || i === 0 })).filter((x) => x.keep),
    resolveHref: (h) => ({ index: Number(h), anchor: () => 0 }),
    splitTOCHref: (h) => [Number(h), null],
    getTOCFragment: (doc) => doc.body,
  }
}
