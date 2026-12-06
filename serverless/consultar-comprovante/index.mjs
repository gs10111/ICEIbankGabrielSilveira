import { S3Client, GetObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBClient } from '@aws-sdk/client-dynamodb';
import { DynamoDBDocumentClient, GetCommand } from '@aws-sdk/lib-dynamodb';
import { createHmac, timingSafeEqual } from 'node:crypto';

const BUCKET = process.env.BUCKET || 'iceibank-comprovantes';
const TABELA = process.env.TABELA || 'comprovantes';
const ENDPOINT = process.env.AWS_ENDPOINT_URL;

const s3 = new S3Client({ forcePathStyle: Boolean(ENDPOINT) });
const dynamo = DynamoDBDocumentClient.from(new DynamoDBClient({}));

function responder(statusCode, corpo) {
  return { statusCode, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(corpo) };
}

function contaDoToken(event) {
  const segredo = process.env.JWT_SEGREDO;
  const cabecalhos = event.headers || {};
  const valor = cabecalhos.Authorization || cabecalhos.authorization || '';
  if (!segredo || !valor.startsWith('Bearer ')) return null;
  const partes = valor.slice('Bearer '.length).split('.');
  if (partes.length !== 3) return null;
  try {
    const cabecalho = JSON.parse(Buffer.from(partes[0], 'base64url').toString());
    if (cabecalho.alg !== 'HS256') return null;
    const esperada = createHmac('sha256', segredo).update(`${partes[0]}.${partes[1]}`).digest();
    const recebida = Buffer.from(partes[2], 'base64url');
    if (recebida.length !== esperada.length || !timingSafeEqual(recebida, esperada)) return null;
    const corpo = JSON.parse(Buffer.from(partes[1], 'base64url').toString());
    if (typeof corpo.exp !== 'number' || corpo.exp * 1000 <= Date.now()) return null;
    const idConta = Number.parseInt(corpo.sub, 10);
    return Number.isInteger(idConta) ? idConta : null;
  } catch {
    return null;
  }
}

async function lerDoS3(txId) {
  try {
    const objeto = await s3.send(new GetObjectCommand({ Bucket: BUCKET, Key: `comprovantes/${txId}.json` }));
    return JSON.parse(await objeto.Body.transformToString());
  } catch (erro) {
    if (erro.name === 'NoSuchKey') return null;
    throw erro;
  }
}

export async function handler(event) {
  const idConta = contaDoToken(event);
  if (idConta === null) return responder(401, { erro: 'envie Authorization: Bearer <JWT da agencia> valido' });
  const txId = event.pathParameters?.txId;
  if (!txId) return responder(400, { erro: 'informe o txId: GET /comprovantes/{txId}' });

  let indice;
  try {
    indice = (await dynamo.send(new GetCommand({ TableName: TABELA, Key: { txId } }))).Item;
  } catch (erro) {
    console.error('falha ao consultar o indice', txId, erro);
    return responder(503, { erro: 'indice de comprovantes indisponivel; tente de novo' });
  }
  if (!indice || (Number(indice.idOrigem) !== idConta && Number(indice.idDestino) !== idConta)) {
    return responder(404, { erro: `comprovante ${txId} nao encontrado` });
  }

  const comprovante = await lerDoS3(txId);
  return responder(200, comprovante ?? { ...indice, parcial: true });
}
