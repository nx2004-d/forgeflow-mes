import { ref, onBeforeUnmount } from 'vue'

export function useMobile() {
  if (typeof window === 'undefined' || !window.matchMedia) return ref(false)
  const screen = window.matchMedia('(max-width: 900px)')
  const mobile = ref(screen.matches)
  const update = () => { mobile.value = screen.matches }
  screen.addEventListener('change', update)
  onBeforeUnmount(() => screen.removeEventListener('change', update))
  return mobile
}

// Accept display strings so relative labels such as 浠婃棩浜や粯 stay intact.
export function useListDate(mobile = useMobile()) {
  return value => {
    if (!mobile.value || !value) return value
    const match = String(value).match(/^\d{4}-(\d{2})-(\d{2})(?:[T ]\d{2}:\d{2})?$/)
    return match ? match[1] + '/' + match[2] : value
  }
}
