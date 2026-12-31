import { readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parse } from 'vue/compiler-sfc'
import { expect, test } from 'vitest'

// A structural backstop for new templates. The browser tests exercise the actual conditions and copy.
test('disabled controls have a nearby reason or refer to a shared group explanation', () => {
  const root = fileURLToPath(new URL('../../src/', import.meta.url))
  const missing = []
  for (const file of readdirSync(root, { recursive:true }).filter(name => name.endsWith('.vue'))) {
    const template = parse(readFileSync(join(root, file), 'utf8')).descriptor.template
    if (!template) continue
    function visit(node, parents) {
      const control = ['button','input','select','textarea','fieldset','component'].includes(node.tag) || node.tag?.startsWith('el-')
      const disabled = node.props?.some(p => p.name === 'disabled' ||
        (p.name === 'bind' && ['disabled','aria-disabled','loading'].includes(p.arg?.content)))
      const hidden = node.props?.some(p => p.name === 'hidden' || (p.name === 'type' && p.value?.content === 'hidden'))
      if (control && disabled && !hidden) {
        const nearby = [...parents.slice(-3), node].some(el => el.loc.source.includes('action-reason'))
        const link = node.props.find(p => (p.arg?.content || p.name) === 'aria-describedby')
        const linked = link && [...template.content.matchAll(/<[^>]*\bid="([^"]+)"[^>]*class="[^"]*action-reason[^"]*"/g)]
          .some(([, id]) => link.loc.source.includes(id))
        if (!nearby && !linked) missing.push(file + ':' + node.loc.start.line)
      }
      for (const child of node.children || []) if (child.tag) visit(child, [...parents, node])
    }
    visit(template.ast, [])
  }
  expect(missing).toEqual([])
})
