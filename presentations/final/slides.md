---
theme: default
colorSchema: light
title: JAW
layout: cover
---

# JAW - JSON Accelerator in Wires

---

# Why JSON

<div class="grid grid-cols-[1fr_1.65fr] items-center gap-8 mt-12">
<div>

- JSON is one of the most common HTTP response formats.
- Everybody knows what JSON is.
- It is relatable.

</div>
<div>

<div style="width:520px;height:287.3px;">
  <iframe class="cf-radar-embed" width="800" height="442" src="https://radar.cloudflare.com/embed/TrafficContentTypeXY?theme=light&dateRange=28d&ref=%2Ftraffic" title="Cloudflare Radar - Content type" loading="eager" scrolling="no" style="display:block;border:0;max-width:none;transform:scale(0.65);transform-origin:top left;"></iframe>
</div>

<div class="text-right text-sm"><a href="https://radar.cloudflare.com/traffic" target="_blank" rel="noopener">Cloudflare Radar · live data ↗</a></div>

</div>
</div>

---

# What We Build

- A hardware generator that creates a JSON Parser.
- Uses a subset of [`JSONPath`](https://www.rfc-editor.org/info/rfc9535/) for querying.
- Every query generates new hardware.
    - A new query requires regenerating hardware.
- JSON bytes in, typed binary records out.
- One stage in a hardware pipeline.
- Parse single-line JSON at line rate.

<div class="grid grid-cols-[1fr_auto_1fr] gap-x-3 mt-4">
  <div class="col-span-3 row-start-1 rounded-lg border border-slate-200 bg-slate-50 px-4 py-2">
    <div class="font-semibold mb-1">Single-line JSON input</div>
    <pre class="!m-0 text-sm leading-snug">{"user":{<span class="text-emerald-700 font-semibold">"name":"john"</span>},<span class="text-blue-700 font-semibold">"id":31414926</span>,"sensor":{"status":"ready"}}<span class="ml-2 inline-block select-none rounded bg-amber-100 px-1.5 font-semibold text-amber-900" title="Line feed (0x0A)">↵ LF</span></pre>
  </div>
  <span aria-hidden="true" class="col-start-1 row-start-2 justify-self-center text-2xl leading-none text-slate-400">↓</span>
  <div class="col-start-1 row-start-3 rounded-lg border border-slate-200 bg-slate-50 px-4 py-2">
    <div class="font-semibold mb-1">JAW extracts</div>
    <pre class="!m-0 text-sm leading-relaxed"><span class="text-blue-700 font-semibold">$.id</span>        → Int64
<span class="text-emerald-700 font-semibold">$.user.name</span> → String</pre>
  </div>
  <span aria-hidden="true" class="col-start-2 row-start-3 self-center text-2xl text-slate-400">→</span>
  <div class="col-start-3 row-start-3 rounded-lg border border-slate-200 bg-slate-50 px-4 py-2">
    <div class="font-semibold mb-1">Binary record</div>
    <pre class="!m-0 text-sm leading-relaxed">01 05
<span class="text-blue-700 font-semibold">8e 5a df 01 00 00 00 00</span>
<span class="text-emerald-700 font-semibold">04 00 6a 6f 68 6e …</span></pre>
  </div>
</div>

---

# Design

- Based on [**SPEAR-JSON**](https://doi.org/10.1109/FPL60245.2023.00034).
- Streaming Parser. Not a DOM-style parsing which requires more complex
  recursion.
- Utilize the SPARSE nature of JSON.
- Uses a `Lexer` and a `Pushdown Automata` with different levels of
  parallelism.

<figure class="m-0 mt-8">
  <img class="block w-full" src="/spear-json-figure-1.png" alt="SPEAR-JSON parser flow: a sparse symbol stream drives matches for the top-level id and nested user.name">
  <figcaption class="mt-3 text-sm text-slate-600">
    Gray: emitted symbols. Green: matched paths.<br>
    Hahn, Wildermann, and Teich. <a href="https://doi.org/10.1109/FPL60245.2023.00034">SPEAR-JSON: Selective parsing of JSON to enable accelerated stream processing on FPGAs</a>. FPL 2023, Fig. 1.
  </figcaption>
</figure>

---

# Parameterization

- We use `JsonPathConfig` to parameterize the generator.
- `fields` sets paths, types, and output order.
- `filters` keeps only records with `id == 42` in this example.
- `JsonPathConfig` is also used in our Golden Model for consistency.

```scala
val config = JsonPathConfig(
  fields = Seq(
    FieldSpec(Seq("id"), ValueType.Int64),
    FieldSpec(Seq("user", "name"), ValueType.String, stringBytes = 32)
  ),
  filters = Seq(
    FilterSpec(Seq("id"), CompareOp.Eq, IntLit(BigInt(42)))
  )
)
```

- **Example.**
```text
{"user":{"name":"Ada"},"id":42}  -> id = 42, name = Ada
{"user":{"name":"Ada"},"id":43}  -> rejected
```

---
clicks: 12
---

# System Architecture

<div class="absolute inset-x-14 top-1/2 -translate-y-1/2">

- `extract` finds configured paths and fetches raw values.
- `parser` converts raw values to integers or strings.
- `output` assembles, filters, and serializes binary records.

<ArchitectureWalkthrough class="mt-6" :step="$clicks">

```mermaid
---
config:
  layout: elk
  theme: base
  themeVariables:
    fontSize: '30px'
    lineColor: '#64748b'
    textColor: '#0f172a'
    edgeLabelBackground: '#f8fafc'
  flowchart:
    nodeSpacing: 16
    rankSpacing: 22
    padding: 8
  elk:
    mergeEdges: true
---
flowchart LR
    RX[UartRx]

    subgraph CORE[Accelerator]
        subgraph EXTRACT[extract]
            INPUT[Input<br/>FIFO] --> LEXER[Parallel<br/>Lexer]
            INPUT --> BUFFER[(InputBuffer)]
            LEXER --> FIFO[Channel<br/>FIFO] --> PDA[PDA]
            PDA --> LOADER[Attribute<br/>Loader]
            BUFFER --> LOADER
        end

        subgraph PARSE[parser]
            NUM_UNPACK[FIFO +<br/>ChunkToBytes] --> NUM[Number<br/>Parser]
            STR_UNPACK[FIFO +<br/>ChunkToBytes] --> STR[String<br/>Parser]
        end

        subgraph OUTPUT[output]
            REORDER[Reorder<br/>Queue] --> ASSEMBLER[Record<br/>Assembler]
            ASSEMBLER --> FILTER[Record<br/>Filter]
            ASSEMBLER --> SERIALIZER[Record<br/>Serializer]
            FILTER --> SERIALIZER
        end

        LOADER -->|Values| NUM_UNPACK & STR_UNPACK
        LOADER -->|Order| REORDER
        NUM --> ASSEMBLER
        STR --> ASSEMBLER
    end

    RX --> INPUT
    SERIALIZER --> TX[UartTx]

    style CORE fill:#e2e8f0,stroke:#475569,stroke-width:2px,color:#0f172a
    style EXTRACT fill:#eff6ff,stroke:#3b82f6,color:#172554
    style PARSE fill:#f5f3ff,stroke:#8b5cf6,color:#2e1065
    style OUTPUT fill:#ecfdf5,stroke:#10b981,color:#022c22

    classDef extractNode fill:#dbeafe,stroke:#2563eb,color:#172554
    classDef memoryNode fill:#bfdbfe,stroke:#1d4ed8,color:#172554
    classDef parserNode fill:#ede9fe,stroke:#7c3aed,color:#2e1065
    classDef outputNode fill:#d1fae5,stroke:#059669,color:#022c22
    classDef uartNode fill:#334155,stroke:#64748b,color:#ffffff

    class INPUT,LEXER,FIFO,PDA,LOADER extractNode
    class BUFFER memoryNode
    class NUM_UNPACK,STR_UNPACK,NUM,STR parserNode
    class REORDER,ASSEMBLER,FILTER,SERIALIZER outputNode
    class RX,TX uartNode
```

</ArchitectureWalkthrough>
</div>

---

# FPGA Resource Usage
<!-- TODO: Lucas Add -->

---

# Scala Library

- Runs on the computer and turns JAW's binary reply into values.
- Handles the UART framing: sends one line, waits for the full reply.
- Reads the same `JsonPathConfig` as the hardware, so the layouts match.

```bash
sbt "client/runMain Main /dev/ttyUSB1 client/record.json"
```

```text
{"sensor":{"status":"ready"},"user":{"name":"Ada"},"id":4294967303}

id = 4294967303
user.name = "Ada"
user.profile.city = (missing)
sensor.status = "ready"
```

- Tested in software against the smoke test replies. Not yet run on the board.

---

<img class="block mx-auto mt-8 w-[640px]" src="/its-demo-time.jpg" alt="It’s demo time! A Cybertruck with cracked windows on stage.">

---

# Agile Development

- **Git pre-commit hook:** uses sbt’s `scalafmtOnly` to format staged files.
- GitHub Actions.

```yaml
# Snippet
- name: Check Scala formatting
  run: sbt "scalafmtCheckAll; scalafmtSbtCheck"

- name: Run tests
  run: sbt test

- name: Generate top-level Verilog
  run: |
    sbt "runMain GenerateAcceleratorTop"
    test -s generated/AcceleratorTop.sv
```

---

# Agile Design Process

- **Build, deploy, repeat:** Test each milestone on the FPGA.
- **MVP 1:** LED lights up on a key match.
- **MVP 2:** Stream JSON over UART and extract nested fields.
- Then we build the `extract` stage and returned raw JSON input.
- And finally we build the `parser` and `output` stage and finished `JAW`.
- Kept track of stable versions using `git tags`.

```text
Commit Hash    Tag                Date
6b27b89        MVP1               2026-10-19
7a935d6        MVP2               2026-10-29
4b74fb2        Simple-JSONPath    2026-11-08
e94a72f        JAW                2026-11-20
```

---
layout: center
---

<pre class="jaw-terminal" :class="{ 'jaw-terminal-active': $nav.currentPage === $page }"><code>$ <span class="jaw-command">fortune | cowsay</span><span class="jaw-cow">
 _____________________
/ So long, and thanks \
\ for all the fish.   /
 ---------------------
        \   ^__^
         \  (oo)\_______
            (__)\       )\/\
                ||----w |
                ||     ||</span></code></pre>

<style>
.jaw-terminal {
  position: absolute;
  inset: 0;
  margin: 0;
  padding: 36px 40px;
  border-radius: 0;
  background: #000;
  color: #fff;
  font: 45px/1.05 monospace;
  text-align: left;
  white-space: pre;
}
.jaw-terminal code {
  padding: 0;
  background: none;
  color: inherit;
  font: inherit;
}
.jaw-command {
  display: inline-block;
}
@media (prefers-reduced-motion: no-preference) {
  .jaw-terminal-active .jaw-command {
    animation: jaw-type 1.2s steps(16) 0.25s both;
  }
  .jaw-terminal-active .jaw-cow {
    animation: jaw-print 0s linear 1.6s both;
  }
}
@keyframes jaw-type {
  from { clip-path: inset(0 100% 0 0); }
  to { clip-path: inset(0); }
}
@keyframes jaw-print {
  from { opacity: 0; }
  to { opacity: 1; }
}
</style>


