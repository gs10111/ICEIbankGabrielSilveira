const fs = require('fs');
const path = require('path');

function lerTokenDoEnv() {
  const arquivo = path.join(__dirname, '..', '.env');
  if (!fs.existsSync(arquivo)) return '';
  const linha = fs.readFileSync(arquivo, 'utf-8').split(/\r?\n/).find((l) => l.startsWith('TOKEN_INTERNO='));
  return linha ? linha.slice('TOKEN_INTERNO='.length).trim() : '';
}

const TOKEN = process.env.TOKEN_INTERNO || lerTokenDoEnv();
const URLS = (process.env.AGENCIA_URLS || 'http://localhost:4016,http://localhost:4017,http://localhost:4018').split(',');

const curto = (txId) => txId.slice(0, 8);
const dinheiro = (v) => Number(v).toFixed(2);

async function consultar(url) {
  const resposta = await fetch(`${url}/2pc/transacoes`, {
    headers: { 'x-token-interno': TOKEN },
    signal: AbortSignal.timeout(2000),
  });
  if (!resposta.ok) throw new Error(`resposta ${resposta.status} (token interno correto?)`);
  return resposta.json();
}

async function main() {
  if (!TOKEN) {
    console.error('Defina TOKEN_INTERNO (ou crie o .env na raiz do repositorio).');
    process.exit(1);
  }
  let somaSaldos = 0;
  let somaReservas = 0;
  let foraDoAr = 0;

  for (const [id, url] of URLS.entries()) {
    console.log(`\n=== Agencia ${id} (${url}) ===`);
    let visao;
    try {
      visao = await consultar(url);
    } catch (erro) {
      console.log(`  fora do ar (${erro.message})`);
      foraDoAr++;
      continue;
    }
    console.log(`  lider: ${visao.lider}   vetor: [${visao.vetor.join(', ')}]`);
    for (const c of visao.contas) {
      somaSaldos += Number(c.saldo);
      somaReservas += Number(c.reservado);
      const reserva = Number(c.reservado) > 0 ? `  reservado=${dinheiro(c.reservado)}  disponivel=${dinheiro(c.disponivel)}` : '';
      console.log(`  conta ${c.id}: saldo=${dinheiro(c.saldo)}${reserva}`);
    }
    for (const c of visao.coordenacoes) {
      const pendentes = c.participantes.filter((m) => !m.confirmou).map((m) => m.agencia);
      const aguardando = pendentes.length && c.estado === 'DECIDIDA' ? `  aguardando confirmacao de ${pendentes.join(',')}` : '';
      const comprovante = c.decisao ? `  comprovante=${c.comprovantePublicado ? 'publicado' : 'na caixa de saida'}` : '';
      console.log(`  [coordenador]  ${curto(c.txId)}  estado=${c.estado}  decisao=${c.decisao}${aguardando}${comprovante}`);
    }
    for (const p of visao.participacoes) {
      const o = p.operacao;
      console.log(`  [participante] ${curto(p.txId)}  ${o.tipo} conta ${o.idConta} valor ${dinheiro(o.valor)}  estado=${p.estado}`);
    }
    if (visao.coordenacoes.length + visao.participacoes.length === 0) console.log('  (nenhuma transacao)');
  }

  console.log('\n=== Invariante ===');
  if (foraDoAr) console.log(`  (${foraDoAr} agencia(s) fora do ar: a soma abaixo esta incompleta)`);
  console.log(`  soma dos saldos:   ${dinheiro(somaSaldos)}`);
  console.log(`  soma das reservas: ${dinheiro(somaReservas)}${somaReservas > 0 ? '   <- dinheiro em duvida' : ''}`);
}

main();
