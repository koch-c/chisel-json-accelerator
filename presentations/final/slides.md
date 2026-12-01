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

    RX --> BATCHER[Byte<br/>Batcher] --> INPUT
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
    class RX,BATCHER,TX uartNode
```

</ArchitectureWalkthrough>
</div>

---

# Design Space Exploration

How much parallelism improves the complete accelerator?

| Parameter | What it changes | Values explored |
| --- | --- | --- |
| `pdaWidth` | JSON symbols processed per PDA batch | 1, 2, 4 |
| `numericParsers` | Number of parallel number parsers | 1, 2, 4 |
| `stringParsers` | Number of parallel string parsers | 1, 2, 4 |

- Explore all **3 &times; 3 &times; 3 = 27 configurations**.
- Keep the query, filters, buffer sizes, and other hardware settings fixed.
- Evaluate **throughput, clock frequency, and FPGA resources** together.
- `w2-n2-s1` means PDA width 2, two number parsers, one string parser.

<!--
Design space: DSE.md and src/main/scala/Dse.scala (DseConfig.ids).
The full sweep is build/dse/20261129-211031-generator-27/.
-->

---

# Evaluation Setup

- Simulate `Accelerator` directly to measure the core without UART transfer time.
- **Fixture workloads:** nested mixed fields, sparse padding, long strings,
  and a rejected record.
- **Stress workloads:** dense numbers and dense strings with repeated selected keys.
- Report fixture and stress results separately; include the record reset cycle.

<div class="mt-6 rounded-lg border border-slate-200 bg-slate-50 px-5 py-4">

**Group throughput** = total input bytes / total record service cycles

**Projected MB/s** = bytes/cycle &times; passing implemented clock in MHz

</div>

- Measure synthesis area for all **27**; route **five selected candidates**
  for the Nexys 4 DDR's Artix-7.

<!--
Source: DSE.md, describing the 27-configuration experiment.
Baseline: w2-n1-s1. Simulation uses always-ready output and checks exact bytes.
MB/s uses decimal megabytes. Report passing implementation targets separately
from static timing checks on an existing placement.
-->

---

# FPGA Resource Usage

All 27 configurations synthesized for the Artix-7 at 100 MHz

| Change | Extra LUTs |
| --- | ---: |
| One more string parser | 750 to 1,110 |
| One more number parser | about 400 |
| PDA width 1 &rarr; 2 | about 270 |
| PDA width 2 &rarr; 4 | about 650 |

- Smallest: `w1-n1-s1` at **3,389 LUTs (5.3%)**. Largest: `w4-n4-s4` at
  **8,064 LUTs (12.7%)**. Our default `w2-n1-s1` uses 3,660 (5.8%).
- Every configuration uses **1 block RAM** and **no DSPs**.
- Area is never the limit on this FPGA; the question is what the extra LUTs buy.

<!--
Source: synthesis_results.csv (mapped synthesis, 100 MHz constraint).
Counts are for AcceleratorTop, including the UART wrapper. Of 63,400 LUTs.
String parser cost: 883 (w1-n1), 1,110 (w2-n1), 753 (w4-n1) for 1 to 2.
Number parser: 395 to 412 for 1 to 2. Width: w1->w2 271, w2->w4 658 (n1-s1).
-->

---

# Where the Cycles Go

Cycles to process each record set, compared with our default `w2-n1-s1`

| Configuration | Fixture cycles | Stress cycles |
| --- | ---: | ---: |
| `w2-n1-s1` (default) | 671 | 1,174 |
| PDA width 1 (`w1-n1-s1`) | 697 (+3.9%) | 1,175 |
| PDA width 4 (`w4-n1-s1`) | 670 | 1,174 |
| Two number parsers (`w2-n2-s1`) | 671 | **1,039 (-11.5%)** |
| Two string parsers (`w2-n1-s2`) | 667 (-0.6%) | 1,134 (-3.4%) |
| Two of each (`w2-n2-s2`) | 667 (-0.6%) | **1,003 (-14.6%)** |

- Fixture records barely change: all 27 configurations land within **666 to 697 cycles**.
- Extra parsers only pay off when a record has work for them; **four of either adds nothing** over two.
- PDA width 4 saves one cycle but misses **100 MHz already after synthesis** (slack -4.35 ns).

<!--
Source: simulation_summary.csv and synthesis_results.csv (synth_wns_ns_at_100).
The query extracts one number and three string fields, so extra number parsers
cannot help the fixture records. All width-4 variants have -4.348 ns synthesis slack.
-->

---

# Throughput and Clock Frequency

Five candidates placed and routed; fewer cycles only help if the clock holds

| Configuration | LUTs | Clock | Fixture MB/s | Stress MB/s |
| --- | ---: | ---: | ---: | ---: |
| `w2-n1-s1` (default) | 3,617 | **107 MHz** | **234.7** | 130.5 |
| `w2-n1-s2` | 4,734 | 102 MHz | 225.1 | 128.8 |
| `w2-n2-s2` | 5,170 | 102 MHz | 225.1 | **145.6** |
| `w1-n1-s1` | 3,345 | 104 MHz | 219.6 | 126.7 |
| `w4-n1-s2` | 5,032 | 76 MHz | 168.0 | 96.0 |

- A second string parser costs **5 MHz** to save **0.6%** of the fixture cycles.
- PDA width 4 only passes timing at **76 MHz**: 28% less throughput than the default.

<div class="mt-4 text-sm text-slate-600">
MB/s = bytes/cycle &times; highest passing clock (best of up to three targets). Core only; the UART moves 0.0115 MB/s.
</div>

<!--
Source: routed_results.csv and implementation_attempts.csv.
LUTs are post-route for AcceleratorTop. Static timing estimates on the same
layouts: w2-n1-s1 108, w1-n1-s1 106, w2-n1-s2 103, w2-n2-s2 102, w4-n1-s2 76 MHz.
w4-n1-s2 failed at 100 and 77 MHz and passed at 76 MHz with 0.001 ns slack.
-->

---

# Design Trade-offs

- **Our default `w2-n1-s1` is the best for ordinary records:** highest clock
  and highest fixture throughput, at the second smallest area.
- **`w2-n2-s2` wins only on number-heavy records:** **+11.6%** stress MB/s,
  but **-4.1%** on the fixture records and **+43%** LUTs.
- **Why extra parsers cost clock:** the critical path runs from the parser bank
  to the output assembler, and each parser adds wiring (8.6 ns &rarr; 9.5 ns).
- **Why width 4 fails:** the PDA state is a loop through 16 logic levels per
  cycle, so it cannot simply be pipelined.

<div class="mt-6 rounded-lg border border-blue-200 bg-blue-50 px-5 py-4">
Parallelism only pays off when there is work for it. A register stage between
the parsers and the assembler could change which configuration wins.
</div>

<!--
Sources: routed_results.csv, pareto.csv and route_*/timing_paths.rpt.
Pareto front (LUTs, FFs, BRAM, latency, clock, fixture MB/s): only w1-n1-s1 and
w2-n1-s1. Critical paths: w2-n1-s1 parserBank/unpackStage -> assembler/slots
8.58 ns, 9 levels, 74% routing; w2-n2-s2 9.53 ns, 81% routing; w4-n1-s2
pda/state_stack_2 -> pda/state_stack_2, 16 levels, 12.9 ns at 100 MHz.
The pipelining idea is untested.
-->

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

- Tested in software against the smoke test replies.

---

<img class="block mx-auto mt-8 w-[640px]" src="/its-demo-time.jpg" alt="It’s demo time! A Cybertruck with cracked windows on stage.">

---

# Agile Development

- **Kanban board and weekly standups:** track tasks and sync progress.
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


