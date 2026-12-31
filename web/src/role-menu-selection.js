// A single raw ID set backs both permission editors. Do not derive it from the
// rendered/filter-visible nodes, including unmatched historical assignments.
export function menuIndex(menus = []) {
  const index = new Map()
  function walk(nodes, parent = null) {
    for (const node of nodes || []) {
      const id = String(node.id)
      index.set(id, { id, label: node.label, parent, children: (node.children || []).map(c => String(c.id)) })
      walk(node.children, id)
    }
  }
  walk(menus)
  return index
}
export const idSet = values => new Set((values || []).map(String))
export const numericIds = values => [...values].map(Number).sort((a, b) => a - b)
export function descendants(index, id) {
  const ids = []
  function visit(key) {
    ids.push(key)
    index.get(key)?.children.forEach(visit)
  }
  visit(String(id))
  return ids
}
export function checkState(index, selected, id, linked) {
  id = String(id)
  if (!linked || !index.get(id)?.children.length) return { checked: selected.has(id), mixed: false }
  const branch = descendants(index, id)
  const count = branch.filter(key => selected.has(key)).length
  return { checked: count === branch.length, mixed: count > 0 && count < branch.length }
}
export function toggleMenu(index, previous, id, checked, linked) {
  id = String(id)
  const next = new Set(previous)
  const branch = linked ? descendants(index, id) : [id]
  branch.forEach(key => checked ? next.add(key) : next.delete(key))
  // Preserve all untouched raw assignments. Reconcile only the ancestor path
  // of a linked change, exactly as a linked tree supplies half-checked IDs.
  if (linked) {
    for (let parent = index.get(id)?.parent; parent != null; parent = index.get(parent)?.parent) {
      const assignedChild = index.get(parent).children.some(child => descendants(index, child).some(key => next.has(key)))
      if (assignedChild) next.add(parent)
      else next.delete(parent)
    }
  }
  return next
}
export function visibleMenuRows(menus, index, selected, expanded, keyword, onlyAssigned) {
  const word = keyword.trim().toLocaleLowerCase()
  const rows = []
  function matching(node, ancestorMatch = false) {
    const id = String(node.id)
    const ownMatch = ancestorMatch || !word || String(node.label || '').toLocaleLowerCase().includes(word)
    const children = (node.children || []).map(child => matching(child, ownMatch)).filter(Boolean)
    if (!(ownMatch && (!onlyAssigned || selected.has(id))) && !children.length) return null
    return { node, children }
  }
  function flatten(matches, depth = 0) {
    for (const { node, children } of matches) {
      const id = String(node.id)
      const filterActive = !!word || onlyAssigned
      const open = filterActive || expanded.has(id)
      rows.push({ id, label: node.label, depth, children: index.get(id)?.children.length || 0, open })
      if (open) flatten(children, depth + 1)
    }
  }
  flatten(menus.map(node => matching(node)).filter(Boolean))
  return rows
}
