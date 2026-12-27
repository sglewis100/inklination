// The part of the reader that runs in Android's WebView. It lays the book out and says what happens;
// menus, settings and everything that is saved are in Kotlin.
if (!Array.prototype.findLastIndex) Array.prototype.findLastIndex = function (f) { for (let i = this.length - 1; i >= 0; i--) if (f(this[i], i, this)) return i; return -1 }

const post = (type, data) => Native.post(JSON.stringify({ type, ...data }))
const fail = (e) => { console.error(e); post('error', { text: String(e?.message ?? e) }) }

let view, book, look = {}, marks = new Map(), hadSelection = false, searching = 0, toc = [], selecting = null
const page = document.getElementById('page')
const SVG = 'http://www.w3.org/2000/svg'
const svg = (tag, at, parent) => { const e = document.createElementNS(SVG, tag); for (const k in at) e.setAttribute(k, at[k]); parent?.append(e); return e }

// Drawing highlights -----------------------------------------------------------------------------

/** Several boxes may come for one line of text; those that overlap would show as darker patches. */
const lines = (rects) => {
  const out = []
  for (const r of Array.from(rects).filter((r) => r.width > 0 && r.height > 0)) {
    const l = out.find((o) => Math.min(o.bottom, r.bottom) - Math.max(o.top, r.top) > Math.min(o.bottom - o.top, r.height) * 0.6 && r.left <= o.right + 3 && r.right >= o.left - 3)
    if (l) { l.left = Math.min(l.left, r.left); l.right = Math.max(l.right, r.right); l.top = Math.min(l.top, r.top); l.bottom = Math.max(l.bottom, r.bottom) }
    else out.push({ left: r.left, right: r.right, top: r.top, bottom: r.bottom })
  }
  return out
}
const drawMark = (rects, { color, style, tag, note }) => {
  const g = svg('g', {})
  const ls = lines(rects)
  const w = 2.5
  for (const { left, right, top, bottom } of ls) {
    const width = right - left
    if (style === 'underline') svg('rect', { x: left, y: bottom - w, width, height: w, fill: color }, g)
    else if (style === 'strikethrough') svg('rect', { x: left, y: (top + bottom) / 2, width, height: w, fill: color }, g)
    else if (style === 'squiggly') {
      const n = Math.max(2, Math.round(width / 5)), s = width / n
      svg('path', { d: `M${left} ${bottom - 1}` + Array.from({ length: n }, (_, i) => `l${s} ${i % 2 ? 3.5 : -3.5}`).join(''), fill: 'none', stroke: color, 'stroke-width': 2 }, g)
    } else {
      const r = svg('rect', { x: left, y: top, width, height: bottom - top, fill: color }, g)
      r.style.opacity = look.color ? 0.55 : 0.32
      r.style.mixBlendMode = 'multiply'
    }
  }
  const end = ls[ls.length - 1]
  const label = (tag ?? '') + (note ? '✎' : '')
  if (end && label) {
    const tw = 7 * label.length + 5
    svg('rect', { x: end.right - 1, y: end.top - 8, width: tw, height: 12, fill: '#fff', stroke: '#000', 'stroke-width': 1 }, g)
    const t = svg('text', { x: end.right + tw / 2 - 1, y: end.top + 1.5, 'text-anchor': 'middle', 'font-size': 10, 'font-weight': 'bold', 'font-family': 'sans-serif', fill: '#000' }, g)
    t.textContent = label
  }
  return g
}

// The book's own page ----------------------------------------------------------------------------

/** Where something inside a section's frame is on the screen. */
const onScreen = (doc, r) => {
  const f = doc.defaultView?.frameElement?.getBoundingClientRect() ?? { left: 0, top: 0 }
  return { left: r.left + f.left, top: r.top + f.top, right: r.right + f.left, bottom: r.bottom + f.top }
}
let textRects = (range) => range.getClientRects()
const boxOf = (range) => {
  const rs = lines(textRects(range)).map((r) => onScreen(range.startContainer.ownerDocument, r)).filter((r) => r.right > 0 && r.left < innerWidth)
  if (!rs.length) return { top: 0, bottom: 0 }
  return { top: Math.min(...rs.map((r) => r.top)), bottom: Math.max(...rs.map((r) => r.bottom)) }
}
const selection = () => {
  for (const { doc, index } of view?.renderer?.getContents?.() ?? []) {
    const s = doc?.getSelection()
    if (s && s.rangeCount && !s.isCollapsed && s.toString().trim()) return { doc, index, sel: s, range: s.getRangeAt(0) }
  }
}
// Marks that touch what was selected --------------------------------------------------------------

const rangeOf = (doc, value) => { try { const r = view.resolveNavigation(value)?.anchor?.(doc); return r?.startContainer ? r : null } catch (e) { return null } }
const from = (a, b) => (a.compareBoundaryPoints(Range.START_TO_START, b) <= 0 ? a : b)
const until = (a, b) => (a.compareBoundaryPoints(Range.END_TO_END, b) >= 0 ? a : b)
const span = (doc, s, e) => { const r = doc.createRange(); r.setStart(s.startContainer, s.startOffset); r.setEnd(e.endContainer, e.endOffset); return r }
const union = (doc, a, b) => span(doc, from(a, b), until(a, b))
const shares = (doc, a, b) => {
  const s = from(a, b) === a ? b : a, e = until(a, b) === a ? b : a
  // Two that only touch have no letters in common.
  if (s.comparePoint(e.endContainer, e.endOffset) < 0) return false
  return !!span(doc, s, e).toString().trim()
}
const BLOCK = 'p,li,div,dd,dt,td,th,h1,h2,h3,h4,h5,h6,blockquote,pre,figcaption'
/** The words of a range, with a line for each paragraph. */
const wordsOf = (range) => {
  const top = range.commonAncestorContainer
  if (top.nodeType === 3) return range.toString().replace(/\s+/g, ' ').trim()
  const walker = top.ownerDocument.createTreeWalker(top, NodeFilter.SHOW_TEXT)
  let out = '', was
  for (let n = walker.nextNode(); n; n = walker.nextNode()) {
    if (!range.intersectsNode(n)) continue
    const t = n.data.slice(n === range.startContainer ? range.startOffset : 0, n === range.endContainer ? range.endOffset : undefined)
    const block = n.parentElement?.closest(BLOCK)
    if (out && block !== was && t.trim()) { out += '\n'; was = block }
    was ??= block
    out += t.replace(/\s+/g, ' ')
  }
  return out.replace(/ *\n\s*/g, '\n').replace(/ +/g, ' ').trim()
}
const letters = (r) => r.toString().replace(/\s+/g, '')
/** Every mark that shares words with [range], and the stretch they cover together. [one] is a single mark that holds all of it. */
const around = (doc, index, range) => {
  const hits = new Map()
  let all = range
  for (let more = true; more; ) {
    more = false
    for (const [value, m] of marks) {
      if (m.index !== index || hits.has(value)) continue
      const r = rangeOf(doc, value)
      if (r && shares(doc, all, r)) { hits.set(value, r); all = union(doc, all, r); more = true }
    }
  }
  if (!hits.size) return { over: [] }
  const [[value, r]] = hits
  const one = hits.size === 1 && letters(r) === letters(all)
  return { over: [...hits.keys()], one, whole: one ? undefined : { text: wordsOf(all), cfi: view.getCFI(index, all) } }
}

const tellSelection = () => {
  const s = selection()
  if (!s) { if (selecting) { selecting = null; post('unselect') } return }
  selecting = { index: s.index, range: s.range.cloneRange() }
  post('select', { text: s.sel.toString().replace(/\s*\n\s*/g, '\n').trim(), cfi: view.getCFI(s.index, s.range), ...around(s.doc, s.index, s.range), ...boxOf(s.range) })
}
// A long press on the space between two words selects nothing by itself, so take the closest word.
let gripped = -9999
const nearest = (doc, x, y) => {
  const s = doc.getSelection()
  if (s.rangeCount && !s.isCollapsed) return
  const at = doc.caretRangeFromPoint(x, y), n = at?.startContainer
  if (n?.nodeType !== 3) return
  const from = Math.max(0, at.startOffset - 60), text = n.data.slice(from, at.startOffset + 60)
  let best, least = 24
  for (const w of new Intl.Segmenter(doc.documentElement.lang || undefined, { granularity: 'word' }).segment(text)) {
    if (!w.isWordLike) continue
    const r = doc.createRange()
    r.setStart(n, from + w.index); r.setEnd(n, from + w.index + w.segment.length)
    for (const b of r.getClientRects()) {
      const far = Math.hypot(Math.max(b.left - x, 0, x - b.right), Math.max(b.top - y, 0, y - b.bottom))
      if (far < least) { least = far; best = r }
    }
  }
  if (!best || performance.now() - gripped < 1500) return
  gripped = performance.now()
  const b = onScreen(doc, best.getClientRects()[0])
  post('grip', { x: (b.left + b.right) / 2 / innerWidth, y: (b.top + b.bottom) / 2 / innerHeight })
}
// Android takes the hyphen it adds at the end of a line for the first letter of the paragraph's first text. When a selection
// starts or ends at that letter, its handle goes to the last hyphen. Two characters without width (Look.kt) come before it.
const steady = (doc) => {
  const s = doc.getSelection()
  if (!s?.rangeCount || s.isCollapsed) return
  const css = (e, part) => doc.defaultView.getComputedStyle(e, part)
  const { startContainer, endContainer } = s.getRangeAt(0)
  for (const n of [startContainer, endContainer]) {
    let e = n.nodeType === 1 ? n : n.parentElement
    while (e && /^(inline|contents|ruby.*)$/.test(css(e).display)) e = e.parentElement
    if (!e || e.hasAttribute('data-ink-lead') || !['none', 'normal'].includes(css(e, '::before').content)) continue
    // A first letter with a look of its own would lose it, and is a text of its own already.
    const own = css(e), first = css(e, '::first-letter')
    if (['fontSize', 'fontFamily', 'fontWeight', 'fontStyle', 'float', 'color', 'textTransform', 'initialLetter'].some((k) => own[k] !== first[k] && !(k === 'float' && first[k] === 'none'))) continue
    e.setAttribute('data-ink-lead', '')
  }
}
let waiting
const watch = (doc) => {
  doc.addEventListener('pointerdown', () => { hadSelection = !!selection() }, true)
  doc.addEventListener('selectionchange', () => { steady(doc); clearTimeout(waiting); waiting = setTimeout(tellSelection, 180) })
  doc.addEventListener('contextmenu', (e) => { e.preventDefault(); nearest(doc, e.clientX, e.clientY) })
  doc.addEventListener('click', (e) => {
    if (e.target.closest?.('a[href]')) return
    const p = doc === document ? { left: e.clientX, top: e.clientY } : onScreen(doc, { left: e.clientX, top: e.clientY, right: 0, bottom: 0 })
    setTimeout(() => {
      if (hadSelection) { hadSelection = false; selection()?.sel.removeAllRanges(); return }
      const c = view?.renderer?.getContents?.().find((c) => c.doc === doc)
      const hit = c?.overlayer?.near?.(e.clientX, e.clientY)
      if (hit) { post('mark', { cfi: hit.key, ...around(doc, c.index, hit.range), ...boxOf(hit.range) }); return }
      post('tap', { x: p.left / innerWidth, y: p.top / innerHeight })
    })
  })
}
watch(document)

// foliate ignores a page turn while another is being made, so quick ones wait here.
let owed = 0, turning = false, made = Promise.resolve()
/** A jump during a page turn would be ignored as well. */
const jump = async (go) => { if (!view) return; owed = 0; await made; return settle(go).catch(fail) }
// On its way into another section foliate passes places nobody asked for. Only where it ends up counts.
let moving = 0, last = null
const settle = async (go) => {
  moving++
  try { return await go() } finally { if (!--moving && last) { const d = last; last = null; relocated({ detail: d }) } }
}
const turn = async (d) => {
  owed = Math.max(-5, Math.min(5, owed + d))
  if (turning || !view) return
  turning = true
  let over
  made = new Promise((f) => (over = f))
  try { while (owed) { const s = Math.sign(owed); owed -= s; await settle(() => (s > 0 ? view.next() : view.prev())) } } catch (e) { owed = 0; fail(e) }
  turning = false
  over()
}

// Every new layout starts its page a little earlier, so while settings are tried the place stays the one they started from.
let home = null

const flat = (items, level = 0, out = []) => { for (const i of items ?? []) { out.push({ id: i.id, label: (i.label ?? '').replace(/\s+/g, ' ').trim(), href: i.href, level }); flat(i.subitems, level + 1, out) } return out }

const clean = (el) => {
  const c = el.cloneNode(true)
  for (const x of c.querySelectorAll('script,style,img,svg')) x.remove()
  for (const a of c.querySelectorAll('a')) if (/^[\s↩↑⬆︎^←]*$/u.test(a.textContent)) a.remove()
  const blocks = c.querySelectorAll('p,li,div,dd')
  const t = blocks.length ? Array.from(blocks).filter((b) => !b.querySelector('p,li,div,dd')).map((b) => b.textContent.replace(/\s+/g, ' ').trim()).filter((x) => x) : []
  const all = c.textContent.replace(/\s+/g, ' ').trim()
  return t.join('').replace(/\s/g, '').length > all.replace(/\s/g, '').length * 0.8 ? t.join('\n\n') : all
}
/** The text of a footnote, or null when the link only leads somewhere else in the book. */
const footnote = async (a, href) => {
  const type = (e) => (e?.getAttributeNS?.('http://www.idpf.org/2007/ops', 'type') ?? '') + ' ' + (e?.getAttribute?.('role') ?? '')
  const said = /noteref/.test(type(a))
  const small = /^[\s[(]*(?:\d{1,4}|[*†‡§¶]{1,3}|[a-z]|[ivx]{1,5})[\s\])]*$/i.test(a.textContent)
  const raised = a.closest('sup') || a.querySelector('sup') || /super/.test(getComputedStyle(a).verticalAlign)
  if (!said && !(small && raised)) return null
  const to = await book.resolveHref(href)
  if (!to) return null
  const doc = await book.sections[to.index]?.createDocument?.()
  let el = doc && to.anchor?.(doc)
  if (el?.startContainer) el = el.startContainer.nodeType === 1 ? el.startContainer : el.startContainer.parentElement
  if (!el?.closest) return null
  if (/^(a|span|sup|b|i|em|strong)$/i.test(el.localName)) el = el.closest('li,p,aside,dd,div,td') ?? el
  let text = clean(el)
  // Kindle books and some others only mark where a note starts.
  if (text.length < 5) { const n = el.nextElementSibling; if (n) text = (text + ' ' + clean(n)).trim() }
  return text && text.length < 4000 ? text : null
}

const relocated = ({ detail: d }) => {
  if (moving) { last = d; return }
  const r = view.renderer
  const top = toc.find((t) => t.id === d.tocItem?.id)
  let at = top ? toc.indexOf(top) : -1
  while (at > 0 && toc[at].level > 0) at--
  const chapters = toc.filter((t) => t.level === 0)
  const pages = r.pages ? r.pages - 2 : 1
  post('place', {
    fraction: Math.min(1, d.fraction ?? 0), start: d.location ? d.location.current / (d.location.total || 1) : 0, cfi: d.cfi,
    page: (d.location?.current ?? 0) + 1, pages: Math.max(1, d.location?.total ?? 1),
    chapter: top?.label ?? '', chapterNo: at < 0 ? 0 : chapters.indexOf(toc[at]) + 1, chapters: chapters.length, tocId: top?.id ?? -1,
    screen: Math.max(1, Math.min(pages, r.page || 1)), screens: Math.max(1, pages), section: d.section?.current ?? 0,
    left: d.location && d.location.total ? Math.max(0, d.time.section / (d.time.total || 1)) : 0,
    print: d.pageItem?.label ?? '', end: !!r.atEnd, reason: d.reason ?? '',
  })
}

const attributes = () => {
  const r = view?.renderer
  if (!r) return
  const l = look
  Object.assign(page.style, { padding: `${l.top}px ${l.right}px ${l.bottom}px ${l.left}px` })
  if (view.isFixedLayout) { r.setAttribute('zoom', 'fit-page'); return }
  r.setAttribute('margin', '0px')
  r.setAttribute('gap', l.columns > 1 ? '6%' : '0.6%')
  r.setAttribute('max-block-size', '9999px')
  r.setAttribute('max-column-count', String(l.columns))
  r.setAttribute('max-inline-size', l.columns > 1 ? `${Math.max(100, Math.floor((innerWidth - l.left - l.right) / l.columns))}px` : '9999px')
  r.setStyles?.(l.css)
}

window.R = {
  async open(o) {
    try {
      look = o.look
      const blob = await (await fetch('/book')).blob()
      const file = new File([blob], o.name)
      await import('./foliate/view.js')
      ;({ textRects } = await import('./foliate/overlayer.js'))
      const { makeBook } = await import('./foliate/view.js')
      book = o.format === 'txt' ? await (await import('./text.js')).makeText(file, o.title) : await makeBook(file)
      view = document.createElement('foliate-view')
      page.append(view)
      view.addEventListener('relocate', relocated)
      view.addEventListener('load', ({ detail: { doc } }) => watch(doc))
      view.addEventListener('external-link', (e) => { e.preventDefault(); post('web', { href: e.detail.href }) })
      view.addEventListener('link', (e) => {
        e.preventDefault()
        const { a, href } = e.detail
        footnote(a, href).catch(() => null).then((text) => text ? post('note', { text, href }) : post('jump', { href }))
      })
      view.addEventListener('draw-annotation', ({ detail: { draw, annotation } }) => draw(drawMark, annotation))
      view.addEventListener('create-overlay', ({ detail: { index } }) => { for (const m of marks.values()) if (m.index === index) view.addAnnotation(m).catch(() => {}) })
      await view.open(book)
      toc = flat(book.toc)
      attributes()
      const fr = view.getSectionFractions?.() ?? []
      const starts = []
      for (const t of toc) if (t.level === 0) try { const to = await book.resolveHref(t.href); if (to) starts.push(fr[to.index] ?? 0) } catch (e) { /* a broken entry */ }
      const rtl = book.dir === 'rtl' || view.language?.direction === 'rtl'
      post('ready', { toc, starts: [...new Set(starts)], rtl, fixed: view.isFixedLayout, hasPrint: !!book.pageList?.length })
      if (o.marks) this.marks(o.marks)
      let at = o.at ? view.resolveNavigation(o.at) : null
      if (at && at.index >= 0) await view.goTo(o.at)
      if (!view.lastLocation && o.fraction > 0) await view.goToFraction(o.fraction)
      if (!view.lastLocation) await view.init({ showTextStart: false })
      post('shown')
    } catch (e) { fail(e) }
  },
  look(l) { home ??= view?.lastLocation?.cfi; look = l; attributes(); this.redraw() },
  /** Lays the page out from the start, as opening the book does, and says when it is there. */
  async fresh() {
    try {
      const r = view?.renderer, at = home ?? view?.lastLocation?.cfi
      if (r?.reload && at) await jump(() => r.reload((doc) => rangeOf(doc, at) ?? 0))
    } finally { requestAnimationFrame(() => requestAnimationFrame(() => post('fresh'))) }
  },
  next() { home = null; turn(1) },
  prev() { home = null; turn(-1) },
  goTo(t) { home = null; return jump(() => view.goTo(t)) },
  goToFraction(f) { home = null; return jump(() => view.goToFraction(f)) },
  /** Replaces every highlight with [list]. */
  marks(list) {
    const next = new Map(list.map((m) => [m.value, m]))
    for (const [k, m] of marks) if (!next.has(k)) view.deleteAnnotation(m).catch(() => {})
    for (const [k, m] of next) {
      const old = marks.get(k)
      if (old && old.color === m.color && old.style === m.style && old.tag === m.tag && old.note === m.note) { next.set(k, old); continue }
      try { m.index = view.resolveNavigation(k)?.index } catch (e) { continue }
      if (m.index != null) view.addAnnotation(m).catch(() => {})
    }
    marks = next
  },
  redraw() { for (const { overlayer } of view?.renderer?.getContents?.() ?? []) overlayer?.redraw?.() },
  unselect() { selecting = null; view?.deselect() },
  async search(query) {
    const me = ++searching
    if (!query) { view.clearSearch(); return }
    try {
      let n = 0
      for await (const r of view.search({ query, matchCase: false, matchDiacritics: false, matchWholeWords: false })) {
        if (me !== searching) return
        if (r === 'done') break
        if (r.subitems) { n += r.subitems.length; post('found', { id: me, label: r.label, items: r.subitems.map(({ cfi, excerpt }) => ({ cfi, ...excerpt })) }) }
        else if (r.progress != null) post('searched', { id: me, progress: r.progress })
        if (n > 500) break
        await new Promise((f) => setTimeout(f))
      }
      if (me === searching) post('searched', { id: me, progress: 1, done: true })
    } catch (e) { post('searched', { id: me, progress: 1, done: true }) }
  },
}
post('loaded')
