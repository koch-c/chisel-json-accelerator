<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'

const props = defineProps<{ step: number }>()

// Walk through the core data flow; the UART wrapper is shown only in the diagram.
const stages = [
  { id: 'INPUT', title: 'Input FIFO', bullets: ['Queues 8-byte batches from the UART wrapper.', 'Feeds the lexer and input buffer.'] },
  { id: 'LEXER', title: 'Parallel Lexer', bullets: ['Scans 8 bytes in parallel.', 'Emits symbols with byte offsets.'] },
  { id: 'FIFO', title: 'Channel FIFO', bullets: ['Absorbs bursts of up to 8 symbols.', 'Feeds up to pdaWidth symbols per cycle (default 2).'] },
  { id: 'PDA', title: 'Pushdown Automaton', bullets: ['Tracks JSON paths on a stack.', 'Reports matching value ranges.'] },
  { id: 'BUFFER', title: 'Input Buffer', bullets: ['Stores the original JSON bytes.'] },
  { id: 'LOADER', title: 'Attribute Loader', bullets: ['Fetches matching value bytes.', 'Sends chunks and records their order.'] },
  { id: ['NUM_UNPACK', 'STR_UNPACK'], title: 'FIFO + ChunkToBytes', bullets: ['Each lane buffers its chunks in two queues.', 'Feeds one byte at a time.'] },
  { id: ['NUM', 'STR'], title: 'Number + String Parsers', bullets: ['Parse by type.'] },
  { id: 'REORDER', title: 'Reorder Queue', bullets: ['Tracks field IDs and parser channels.', 'Marks record boundaries.'] },
  { id: 'ASSEMBLER', title: 'Record Assembler', bullets: ['Fills field slots in configured order.', 'Records each field’s status.'] },
  { id: 'FILTER', title: 'Record Filter', bullets: ['Keeps records only if all predicates pass.'] },
  { id: 'SERIALIZER', title: 'Record Serializer', bullets: ['Sends one outcome byte.', 'Adds statuses and payload if kept.'] },
]

const active = computed(() => stages[props.step - 1])
const diagram = ref<HTMLElement>()
const highlight = ref<Record<string, string>>()
let resize: ResizeObserver | undefined
let mutation: MutationObserver | undefined
let observedShadow: ShadowRoot | undefined

function updateHighlight() {
  const root = diagram.value
  const shadow = root?.querySelector('.mermaid')?.shadowRoot ?? undefined
  if (shadow !== observedShadow) {
    mutation?.disconnect()
    if (shadow) mutation?.observe(shadow, { childList: true })
    observedShadow = shadow
  }

  const stage = active.value
  if (!root || !shadow || !stage) {
    highlight.value = undefined
    return
  }

  const frame = root.getBoundingClientRect()
  const ids = [stage.id].flat()
  // Match Mermaid node IDs independently of Slidev's generated prefix.
  const boxes = ids.flatMap(id => {
    const node = shadow.querySelector(`svg g.node[id*="flowchart-${id}-"]`)
    return node ? [node.getBoundingClientRect()] : []
  })
  if (!frame.width || !frame.height || boxes.length !== ids.length) {
    highlight.value = undefined
    return
  }

  const left = Math.min(...boxes.map(box => box.left))
  const top = Math.min(...boxes.map(box => box.top))
  const right = Math.max(...boxes.map(box => box.right))
  const bottom = Math.max(...boxes.map(box => box.bottom))

  // Percentages keep the overlay aligned when Slidev scales the slide.
  highlight.value = {
    left: `${(left - frame.left) / frame.width * 100}%`,
    top: `${(top - frame.top) / frame.height * 100}%`,
    width: `${(right - left) / frame.width * 100}%`,
    height: `${(bottom - top) / frame.height * 100}%`,
  }
}

watch(active, updateHighlight, { flush: 'post' })

onMounted(() => {
  // The diagram resizes after Mermaid's initial asynchronous render.
  mutation = new MutationObserver(updateHighlight)
  resize = new ResizeObserver(updateHighlight)
  resize.observe(diagram.value!)
  updateHighlight()
})
onUnmounted(() => {
  resize?.disconnect()
  mutation?.disconnect()
})
</script>

<template>
  <div class="relative">
    <div ref="diagram">
      <slot />
    </div>
    <div v-if="highlight" class="architecture-target" :style="highlight" aria-hidden="true">
      <svg class="architecture-pointer" viewBox="0 0 24 24">
        <path d="M3 3L21 21M12 21H21V12" fill="none" stroke="white" stroke-width="6" stroke-linecap="round" stroke-linejoin="round" />
        <path d="M3 3L21 21M12 21H21V12" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round" />
      </svg>
    </div>
    <div v-if="active" class="architecture-callout absolute inset-x-0 top-full mt-4 rounded-lg border border-slate-200 bg-slate-50 px-4 py-2 text-base">
      <div class="font-semibold">{{ active.title }}</div>
      <ul class="!my-0">
        <li v-for="bullet in active.bullets" :key="bullet">{{ bullet }}</li>
      </ul>
    </div>
  </div>
</template>

<style scoped>
.architecture-target {
  position: absolute;
  pointer-events: none;
  border-radius: 2px;
  outline: 2px solid currentColor;
  outline-offset: 2px;
  color: #e11d48;
}

.architecture-pointer {
  position: absolute;
  right: calc(100% + 2px);
  bottom: calc(100% + 2px);
  width: 22px;
  height: 22px;
  overflow: visible;
}
</style>
