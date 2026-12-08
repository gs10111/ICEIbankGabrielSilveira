// Gera index.html e compositions/*.html a partir da lista de blocos abaixo.
// Rode `node build.mjs` depois de mudar tempos, legendas ou prints.
// `node build.mjs sprint4` gera a versão curta, só da Sprint 4, em ../video-sprint4/.
import { writeFileSync, mkdirSync, readFileSync, cpSync } from "node:fs";

const CURTA = process.argv[2] === "sprint4";
const OUT = CURTA ? "../video-sprint4" : ".";

const FADE = 0.4;
const VIEW = { x: 140, y: 178, w: 1640, h: 680 };

const blocosCompletos = [
  { id: "abertura", kind: "abertura", dur: 15 },
  { id: "arquitetura", kind: "arquitetura", dur: 35,
    tag: "Bloco 1 · Arquitetura", titulo: "Três agências, uma líder e a nuvem ao lado",
    legenda: "3 agências · contas por id % 3 · líder coordena o 2PC · nuvem fora do caminho crítico" },
  { id: "subida", tag: "Bloco 2 · Parte A", titulo: "Subindo tudo com docker compose",
    legenda: "docker compose: 3 agências + RabbitMQ + frontend + LocalStack · estado em volume, escrita atômica",
    shots: [["compose-up.png", 20], ["persistencia-volume.png", 20]] },
  { id: "frontend", tag: "Bloco 3 · Sprints 1 a 3", titulo: "Frontend, linha do tempo e app",
    legenda: "Sprint 1–2: JWT, relógio vetorial, eventos via RabbitMQ · Sprint 3: app Flutter",
    shots: [["frontend-1.png", 13], ["linha-do-tempo-front.png", 13, 1100], ["linha-do-tempo-causal.png", 20], ["app-lider-atual.png", 14, 560]] },
  { id: "bully", tag: "Bloco 4 · Sprint 3", titulo: "Eleição de líder (Bully)",
    legenda: "Bully: a líder cai, a maior agência viva assume; ela volta e retoma",
    shots: [["eleicao-inicial.png", 15], ["failover.png", 15], ["failover-retorno.png", 15]] },
  { id: "token", tag: "Bloco 5 · Parte A", titulo: "Rotas internas protegidas",
    legenda: "rotas entre agências exigem x-token-interno (sem default no código)",
    shots: [["token-interno-401.png", 30]] },
  { id: "doispc", tag: "Bloco 6 · Partes B e C", titulo: "2PC: COMMIT e ABORT",
    legenda: "fase 1: reserva + voto durável · fase 2: decisão durável · COMMIT só com todos SIM",
    shots: [["2pc-commit.png", 35], ["2pc-abort.png", 35]] },
  { id: "falhas", tag: "Bloco 7 · Parte D", titulo: "Falhas no meio do protocolo",
    legenda: "votou SIM e caiu: volta, consulta a coordenadora e aplica · sem coordenadora, o 2PC bloqueia",
    shots: [["falha-participante.png", 28], ["falha-coordenador.png", 27], ["bloqueio.png", 45]] },
  { id: "observa", tag: "Bloco 8 · Parte E", titulo: "Observabilidade: transacoes.js",
    legenda: "transacoes.js: saldos, reservas, coordenações, participações e o invariante",
    shots: [["transacoes-js.png", 30]] },
  { id: "nuvem", tag: "Bloco 9 · Parte F", titulo: "Nuvem local com LocalStack",
    legenda: "SNS → SQS → Lambda → S3 + DynamoDB · API só para a dona da conta (200 / 401 / 404)",
    shots: [["localstack-saude.png", 22], ["comprovante-s3-dynamo.png", 30], ["api-comprovante.png", 28]] },
  { id: "outbox", tag: "Bloco 10 · Funcionalidade adicional", titulo: "Nuvem fora do ar + outbox",
    legenda: "nuvem caiu: a transferência conclui; o comprovante espera na caixa de saída e sai quando ela volta",
    shots: [["nuvem-fora-do-ar.png", 33], ["outbox.png", 37]] },
  { id: "testes", kind: "testes", dur: 35, tag: "Bloco 11", titulo: "Testes e histórico",
    legenda: "230 backend · 15 Lambdas · 17 frontend · 49 app · TDD, commits incrementais" },
  { id: "encerramento", kind: "encerramento", dur: 15 },
];

// Versão curta: só a Sprint 4, com os mesmos prints e tempos menores (~4 min).
const blocosSprint4 = [
  { id: "abertura", kind: "abertura", dur: 10 },
  { id: "arquitetura", kind: "arquitetura", dur: 25,
    tag: "Sprint 4 · Visão geral", titulo: "A líder coordena o 2PC, a nuvem fica ao lado",
    legenda: "3 agências · contas por id % 3 · a líder Bully coordena o 2PC · nuvem fora do caminho crítico" },
  { id: "doispc", tag: "Sprint 4 · Partes B e C", titulo: "2PC: COMMIT e ABORT",
    legenda: "fase 1: reserva + voto durável · fase 2: decisão durável · COMMIT só com todos SIM",
    shots: [["2pc-commit.png", 22], ["2pc-abort.png", 18]] },
  { id: "falhas", tag: "Sprint 4 · Parte D", titulo: "Falhas no meio do protocolo",
    legenda: "votou SIM e caiu: volta, consulta a coordenadora e aplica · sem coordenadora, o 2PC bloqueia",
    shots: [["falha-participante.png", 16], ["falha-coordenador.png", 14], ["bloqueio.png", 22]] },
  { id: "token", tag: "Sprint 4 · Parte A", titulo: "Rotas internas protegidas",
    legenda: "rotas entre agências exigem x-token-interno (sem default no código)",
    shots: [["token-interno-401.png", 14]] },
  { id: "observa", tag: "Sprint 4 · Parte E", titulo: "Observabilidade: transacoes.js",
    legenda: "transacoes.js: saldos, reservas, coordenações, participações e o invariante",
    shots: [["transacoes-js.png", 15]] },
  { id: "nuvem", tag: "Sprint 4 · Parte F", titulo: "Nuvem local com LocalStack",
    legenda: "SNS → SQS → Lambda → S3 + DynamoDB · API só para a dona da conta (200 / 401 / 404)",
    shots: [["comprovante-s3-dynamo.png", 20], ["api-comprovante.png", 18]] },
  { id: "outbox", tag: "Sprint 4 · Funcionalidade adicional", titulo: "Nuvem fora do ar + outbox",
    legenda: "nuvem caiu: a transferência conclui; o comprovante espera na caixa de saída e sai quando ela volta",
    shots: [["nuvem-fora-do-ar.png", 18], ["outbox.png", 20]] },
  { id: "testes", kind: "testes", dur: 20, tag: "Sprint 4 · Testes", titulo: "Testes e histórico",
    legenda: "230 backend · 15 Lambdas · 17 frontend · 49 app · TDD, commits incrementais" },
  { id: "encerramento", kind: "encerramento", dur: 8 },
];

const blocos = CURTA ? blocosSprint4 : blocosCompletos;
for (const b of blocos) if (b.shots) b.dur = b.shots.reduce((s, x) => s + x[1], 0);

const sizes = JSON.parse(readFileSync("assets/ev/sizes.json", "utf8"));
const esc = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");

const baseCss = `
    #root { position: absolute; inset: 0; background: #16171a; font-family: Inter, sans-serif; color: #e8eaed; overflow: hidden; }
    .wrap { position: absolute; inset: 0; }
    .head { position: absolute; left: 140px; top: 66px; width: 1640px; height: 96px; }
    .tag { font-family: "JetBrains Mono", monospace; font-weight: 600; font-size: 28px; line-height: 1; color: #7cc4ff; letter-spacing: 0.02em; }
    .titulo { margin-top: 12px; font-size: 46px; font-weight: 700; letter-spacing: -0.02em; color: #f4f6f8; }
    .legenda { position: absolute; left: 140px; top: 884px; width: 1640px; height: 84px; display: flex; align-items: center; justify-content: center; text-align: center;
      padding: 0 36px; background: rgba(10, 12, 16, 0.82); border: 1px solid rgba(124, 196, 255, 0.28); border-radius: 14px; font-size: 29px; font-weight: 500; color: #f1f3f5; }
`;

function scene(id, css, body, script) {
  return `<template>
  <style>${baseCss}${css}
  </style>
  <div id="root" data-composition-id="${id}" data-width="1920" data-height="1080">
${body}
  </div>
  <script>
    const tl = gsap.timeline({ paused: true });
${script}
    window.__timelines["${id}"] = tl;
  </script>
</template>
`;
}

function headAndLegend(b) {
  return {
    html: `    <div id="${b.id}-head" class="head"><div class="tag">${esc(b.tag)}</div><div class="titulo">${esc(b.titulo)}</div></div>
    <div id="${b.id}-legenda" class="legenda">${esc(b.legenda)}</div>`,
    js: `    tl.fromTo("#${b.id}-head", { opacity: 0, y: -16 }, { opacity: 1, y: 0, duration: 0.6, ease: "power3.out" }, 0.1);
    tl.fromTo("#${b.id}-legenda", { opacity: 0, y: 20 }, { opacity: 1, y: 0, duration: 0.6, ease: "power3.out" }, 0.5);
    tl.to(["#${b.id}-head", "#${b.id}-legenda"], { opacity: 0, duration: ${FADE}, ease: "power1.in" }, ${b.dur - FADE - 0.05});`,
  };
}

function shotsScene(b) {
  const hl = headAndLegend(b);
  let t = 0, html = "", js = "";
  b.shots.forEach(([file, dur, wWant], i) => {
    const [iw, ih] = sizes[file];
    let w = Math.min(wWant || VIEW.w, VIEW.w);
    let h = Math.round((ih * w) / iw);
    const sid = `${b.id}-s${i + 1}`;
    const left = VIEW.x + (VIEW.w - w) / 2;
    const top = h <= VIEW.h ? VIEW.y + (VIEW.h - h) / 2 : VIEW.y;
    const vh = Math.min(h, VIEW.h);
    html += `    <div id="${sid}" class="clip shot" data-start="${t}" data-duration="${dur}" data-track-index="${i + 1}">
      <div id="${sid}-win" class="win" data-layout-allow-overflow style="left:${left}px; top:${top}px; width:${w}px; height:${vh}px;">
        <img id="${sid}-img" src="assets/ev/${file}" style="width:${w}px; height:${h}px;" alt="" />
      </div>
    </div>\n`;
    js += `    tl.fromTo("#${sid}-win", { opacity: 0, scale: 0.985 }, { opacity: 1, scale: 1, duration: ${FADE + 0.2}, ease: "power2.out" }, ${t + 0.05});\n`;
    if (h <= VIEW.h) js += `    tl.fromTo("#${sid}-img", { scale: 1 }, { scale: 1.035, duration: ${dur - 0.5}, ease: "none" }, ${t + 0.3});
`;
    if (h > VIEW.h) {
      const hold = Math.min(3, dur * 0.12);
      js += `    tl.fromTo("#${sid}-img", { y: 0 }, { y: ${-(h - VIEW.h)}, duration: ${(dur - 2 * hold - FADE).toFixed(2)}, ease: "sine.inOut" }, ${(t + hold).toFixed(2)});\n`;
    }
    js += `    tl.to("#${sid}-win", { opacity: 0, duration: ${FADE}, ease: "power1.in" }, ${(t + dur - FADE - 0.05).toFixed(2)});\n`;
    t += dur;
  });
  const css = `
    .shot { position: absolute; inset: 0; }
    .win { position: absolute; overflow: hidden; border-radius: 12px; background: #1e1f22; box-shadow: 0 24px 60px rgba(0,0,0,0.55), 0 0 0 1px rgba(255,255,255,0.07); }
    .win img { display: block; }`;
  return scene(b.id, css, `${hl.html}\n${html}`, `${hl.js}\n${js}`);
}

function cardScene(b, linhas, extraCss = "") {
  const css = `
    .card { position: absolute; left: 240px; top: 300px; width: 1440px; }
    .marca { font-family: "JetBrains Mono", monospace; font-weight: 600; font-size: 28px; line-height: 1; color: #7cc4ff; letter-spacing: 0.08em; }
    .grande { margin-top: 26px; font-size: 96px; font-weight: 800; letter-spacing: -0.035em; color: #f6f8fa; line-height: 1.02; }
    .sub { margin-top: 30px; font-size: 36px; font-weight: 500; color: #b9c2cc; line-height: 1.35; }
    .barra { position: absolute; left: 240px; top: 270px; width: 120px; height: 6px; background: #7cc4ff; border-radius: 3px; transform-origin: left center; }${extraCss}`;
  const html = `    <div id="${b.id}-barra" class="barra"></div>
    <div class="card">
${linhas.map((l, i) => `      <div id="${b.id}-l${i + 1}" class="${l[0]}">${l[1]}</div>`).join("\n")}
    </div>`;
  let js = `    tl.fromTo("#${b.id}-barra", { scaleX: 0 }, { scaleX: 1, duration: 0.7, ease: "power3.out" }, 0.2);\n`;
  linhas.forEach((_, i) => {
    js += `    tl.fromTo("#${b.id}-l${i + 1}", { opacity: 0, y: 28 }, { opacity: 1, y: 0, duration: 0.7, ease: "power3.out" }, ${(0.35 + i * 0.3).toFixed(2)});\n`;
  });
  js += `    tl.fromTo(".card", { x: 0 }, { x: 30, duration: ${b.dur - 1}, ease: "none" }, 0.5);
`;
  js += `    tl.to(["#${b.id}-barra", ".card"], { opacity: 0, duration: ${FADE}, ease: "power1.in" }, ${b.dur - FADE - 0.05});\n`;
  return scene(b.id, css, html, js);
}

function arquitetura(b) {
  const hl = headAndLegend(b);
  const box = (id, x, y, w, h, t1, t2, cls = "") =>
    `      <div id="arq-${id}" class="box ${cls}" style="left:${x}px; top:${y}px; width:${w}px; height:${h}px;"><div class="b1">${t1}</div><div class="b2">${t2}</div></div>`;
  const html = `${hl.html}
    <div class="diag">
      <div id="arq-zona-ag" class="zona" style="left:140px; top:190px; width:900px; height:660px;"><span>agências · Spring Boot · containers</span></div>
      <div id="arq-zona-nv" class="zona nv" style="left:1100px; top:190px; width:680px; height:660px;"><span>nuvem local · LocalStack</span></div>
${box("front", 180, 250, 380, 92, "Frontend React", ":5173 · JWT")}
${box("app", 620, 250, 380, 92, "App Flutter", "offline-first · painel da líder")}
${box("a0", 180, 420, 250, 120, "Agência 0", ":4016 · id % 3 = 0")}
${box("a1", 465, 420, 250, 120, "Agência 1", ":4017 · id % 3 = 1")}
${box("a2", 750, 420, 250, 120, "Agência 2 ★", "líder Bully · coordena o 2PC", "lider")}
${box("rabbit", 180, 640, 820, 92, "RabbitMQ · exchange iceibank.eventos", "eventos entre agências (Sprint 2)")}
${box("sns", 1140, 250, 290, 84, "SNS", "tópico de eventos")}
${box("sqs", 1140, 370, 290, 84, "SQS", "fila do comprovante")}
${box("lg", 1140, 490, 290, 96, "Lambda", "gerar-comprovante")}
${box("s3", 1470, 490, 270, 96, "S3 + DynamoDB", "PDF/JSON · índice")}
${box("api", 1140, 640, 290, 96, "API Gateway", "/comprovantes/{txId}")}
${box("lc", 1470, 640, 270, 96, "Lambda", "consultar-comprovante")}
      <svg id="arq-setas" class="setas" width="1920" height="1080" viewBox="0 0 1920 1080">
        <defs><marker id="arq-ponta" markerWidth="10" markerHeight="10" refX="8" refY="5" orient="auto"><path d="M0,0 L10,5 L0,10 z" fill="#7cc4ff"/></marker></defs>
        <path id="arq-p1" d="M875 540 C 875 600, 305 600, 305 540" /><path id="arq-p2" d="M875 540 C 875 590, 590 590, 590 540" />
        <path id="arq-p3" d="M1000 470 C 1070 470, 1070 292, 1140 292" class="nvp" />
        <path id="arq-p4" d="M1285 334 L1285 370" class="nvp" /><path id="arq-p5" d="M1285 454 L1285 490" class="nvp" />
        <path id="arq-p6" d="M1430 538 L1470 538" class="nvp" /><path id="arq-p7" d="M1430 688 L1470 688" class="nvp" />
        <path id="arq-p8" d="M1605 640 L1605 586" class="nvp" />
      </svg>
      <div id="arq-nota1" class="nota" style="left:500px; top:590px;">2PC: preparar → votar → decidir</div>
      <div id="arq-nota2" class="nota" style="left:985px; top:350px; line-height:1.3;">evento<br/>pós-decisão</div>
    </div>`;
  const css = `
    .diag { position: absolute; inset: 0; }
    .zona { position: absolute; border: 1px dashed rgba(124,196,255,0.35); border-radius: 18px; }
    .zona.nv { border-color: rgba(255,190,110,0.45); }
    .zona span { position: absolute; left: 20px; top: -15px; padding: 0 10px; background: #16171a; font: 600 20px/30px "JetBrains Mono", monospace; color: #7cc4ff; }
    .zona.nv span { color: #ffbe6e; }
    .box { position: absolute; border-radius: 12px; background: #23262c; border: 1px solid rgba(255,255,255,0.1); padding: 14px 20px; }
    .box .b1 { font-size: 27px; font-weight: 700; color: #f4f6f8; }
    .box .b2 { margin-top: 6px; font-family: "JetBrains Mono", monospace; font-weight: 500; font-size: 18px; line-height: 1.3; color: #9aa6b2; }
    .box.lider { background: #1d3550; border-color: #7cc4ff; }
    .setas { position: absolute; left: 0; top: 0; }
    .setas > path { fill: none; stroke: #7cc4ff; stroke-width: 3; marker-end: url(#arq-ponta); }
    .setas > path.nvp { stroke: #ffbe6e; }
    .nota { position: absolute; font-family: "JetBrains Mono", monospace; font-weight: 600; font-size: 18px; line-height: 1; color: #cfe8ff; background: #16171a; padding: 4px 8px; }`;
  const ord = ["front", "app", "a0", "a1", "a2", "rabbit"];
  let js = hl.js + "\n";
  js += `    tl.fromTo(["#arq-zona-ag", "#arq-zona-nv"], { opacity: 0 }, { opacity: 1, duration: 0.6 }, 0.4);\n`;
  ord.forEach((k, i) => (js += `    tl.fromTo("#arq-${k}", { opacity: 0, y: 18 }, { opacity: 1, y: 0, duration: 0.5, ease: "power3.out" }, ${(0.9 + i * 0.5).toFixed(2)});\n`));
  js += `    tl.fromTo("#arq-a2", { boxShadow: "0 0 0 0 rgba(124,196,255,0)" }, { boxShadow: "0 0 0 10px rgba(124,196,255,0.25)", duration: 0.8, ease: "sine.inOut", yoyo: true, repeat: 5 }, 5);\n`;
  js += `    tl.fromTo(["#arq-p1", "#arq-p2", "#arq-nota1"], { opacity: 0 }, { opacity: 1, duration: 0.6 }, 7);\n`;
  const nv = ["sns", "sqs", "lg", "s3", "api", "lc"];
  nv.forEach((k, i) => (js += `    tl.fromTo("#arq-${k}", { opacity: 0, x: 20 }, { opacity: 1, x: 0, duration: 0.5, ease: "power3.out" }, ${(13 + i * 1.2).toFixed(2)});\n`));
  js += `    tl.fromTo(["#arq-p3", "#arq-nota2"], { opacity: 0 }, { opacity: 1, duration: 0.6 }, 12.5);\n`;
  ["p4", "p5", "p6", "p7", "p8"].forEach((p, i) => (js += `    tl.fromTo("#arq-${p}", { opacity: 0 }, { opacity: 1, duration: 0.5 }, ${(14.4 + i * 1.2).toFixed(2)});\n`));
  js += `    tl.fromTo(".diag", { scale: 1 }, { scale: 1.025, duration: ${b.dur - 20}, ease: "none" }, 19.5);
`;
  js += `    tl.to(".diag", { opacity: 0, duration: ${FADE}, ease: "power1.in" }, ${b.dur - FADE - 0.05});\n`;
  return scene(b.id, css, html, js);
}

function testes(b) {
  const hl = headAndLegend(b);
  const log = readFileSync("gitlog.txt", "utf8").trim().split("\n").slice(0, 12);
  const linhas = [
    ["cmd", "$ (cd agencia && mvn -q test)"], ["out", "backend: 230 testes · 0 falhas"],
    ["cmd", "$ (cd serverless && npm test)"], ["out", "ℹ tests 15 · ℹ pass 15 · ℹ fail 0"],
    ["cmd", "$ (cd frontend && npm test)"], ["out", "ℹ tests 17 · ℹ pass 17 · ℹ fail 0"],
    ["cmd", "$ grep -rE '(test|testWidgets)\\(' app_mobile/test | wc -l"], ["out", "49"],
  ];
  const html = `${hl.html}
    <div id="testes-term" class="term">
${linhas.map((l, i) => `      <div id="testes-t${i + 1}" class="${l[0]}">${esc(l[1])}</div>`).join("\n")}
    </div>
    <div id="testes-log" class="term log">
      <div class="cmd">$ git log --oneline | head -12</div>
${log.map((l, i) => `      <div id="testes-g${i + 1}" class="out"><span class="hash">${esc(l.slice(0, 7))}</span>${esc(l.slice(7))}</div>`).join("\n")}
    </div>`;
  const css = `
    .term { position: absolute; left: 140px; top: 190px; width: 700px; height: 660px; padding: 28px 30px; border-radius: 12px; background: #1e1f22; box-shadow: 0 0 0 1px rgba(255,255,255,0.07);
      font-family: "JetBrains Mono", monospace; font-weight: 500; font-size: 23px; line-height: 1.75; color: #e8eaed; }
    .term .cmd { color: #7ee787; }
    .term.log { left: 880px; width: 900px; font-size: 18.5px; line-height: 1.68; white-space: nowrap; overflow: hidden; }
    .hash { color: #ffbe6e; }
    .log .out { overflow: hidden; text-overflow: ellipsis; }`;
  let js = hl.js + "\n";
  linhas.forEach((_, i) => (js += `    tl.fromTo("#testes-t${i + 1}", { opacity: 0 }, { opacity: 1, duration: 0.25 }, ${(0.8 + i * 0.9).toFixed(2)});\n`));
  js += `    tl.fromTo("#testes-log", { opacity: 0, x: 24 }, { opacity: 1, x: 0, duration: 0.6, ease: "power3.out" }, 8.5);\n`;
  log.forEach((_, i) => (js += `    tl.fromTo("#testes-g${i + 1}", { opacity: 0 }, { opacity: 1, duration: 0.25 }, ${(9.2 + i * 0.35).toFixed(2)});\n`));
  js += `    tl.fromTo(["#testes-term", "#testes-log"], { scale: 1 }, { scale: 1.02, duration: ${b.dur - 14}, ease: "none" }, 13.5);
`;
  js += `    tl.to(["#testes-term", "#testes-log"], { opacity: 0, duration: ${FADE}, ease: "power1.in" }, ${b.dur - FADE - 0.05});\n`;
  return scene(b.id, css, html, js);
}

mkdirSync(`${OUT}/compositions`, { recursive: true });
if (CURTA) {
  cpSync("assets", `${OUT}/assets`, { recursive: true });
  for (const f of ["hyperframes.json", "package.json", ".gitignore"]) cpSync(f, `${OUT}/${f}`);
  writeFileSync(`${OUT}/meta.json`, JSON.stringify({ id: "video-sprint4", name: "video-sprint4" }, null, 2));
}
let t = 0, hosts = "";
blocos.forEach((b, i) => {
  let src;
  if (b.kind === "abertura")
    src = cardScene(b, [
      ["marca", "SISTEMAS DISTRIBUÍDOS · PUC MINAS · GABRIEL SILVEIRA"],
      ["grande", CURTA ? "ICEIBank — Sprint 4" : "ICEIBank — banco distribuído"],
      ["sub", CURTA ? "Sprint 4: transferências entre agências com 2PC,<br/>falhas, observabilidade e nuvem local com LocalStack" : "Sprints 1 a 4: agências, relógios vetoriais, mensageria, Bully,<br/>2PC e nuvem local com LocalStack"],
    ]);
  else if (b.kind === "encerramento")
    src = cardScene(b, [
      ["marca", "ICEIBANK · SPRINT 4"],
      ["grande", "Obrigado."],
      ["sub", "Respostas e evidências: <b>RESPOSTAS.md</b> · <b>evidencias/sprint1..4</b> · <b>README.md</b>"],
    ]);
  else if (b.kind === "arquitetura") src = arquitetura(b);
  else if (b.kind === "testes") src = testes(b);
  else src = shotsScene(b);
  writeFileSync(`${OUT}/compositions/${b.id}.html`, src);
  hosts += `      <div id="${b.id}" data-composition-id="${b.id}" data-composition-src="compositions/${b.id}.html" data-start="${t}" data-duration="${b.dur}" data-track-index="1" data-track-kind="graphics" data-width="1920" data-height="1080"></div>\n`;
  console.log(`${String(i).padStart(2)} ${b.id.padEnd(13)} ${String(t).padStart(4)}s  +${b.dur}s`);
  t += b.dur;
});
console.log(`total ${t}s (${Math.floor(t / 60)}:${String(t % 60).padStart(2, "0")})`);

writeFileSync(`${OUT}/index.html`, `<!doctype html>
<html lang="pt-BR">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=1920, height=1080" />
    <script src="https://cdn.jsdelivr.net/npm/gsap@3.14.2/dist/gsap.min.js"></script>
    <style>
      * { margin: 0; padding: 0; box-sizing: border-box; }
      html, body { margin: 0; width: 1920px; height: 1080px; overflow: hidden; background: #16171a; }
      #fundo { position: absolute; inset: 0; background: #16171a; }
    </style>
  </head>
  <body>
    <div id="root" data-composition-id="main" data-start="0" data-duration="${t}" data-width="1920" data-height="1080">
      <div id="fundo"></div>
${hosts}    </div>
    <script>
      const tl = gsap.timeline({ paused: true });
      window.__timelines["main"] = tl;
    </script>
  </body>
</html>
`);
