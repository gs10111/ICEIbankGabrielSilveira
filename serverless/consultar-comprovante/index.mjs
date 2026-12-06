import { S3Client, GetObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBClient } from '@aws-sdk/client-dynamodb';
import { DynamoDBDocumentClient, GetCommand } from '@aws-sdk/lib-dynamodb';

const BUCKET = process.env.BUCKET || 'iceibank-comprovantes';
const TABELA = process.env.TABELA || 'comprovantes';
const ENDPOINT = process.env.AWS_ENDPOINT_URL;

const s3 = new S3Client({ forcePathStyle: Boolean(ENDPOINT) });
const dynamo = DynamoDBDocumentClient.from(new DynamoDBClient({}));

function responder(statusCode, corpo) {
  return { statusCode, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(corpo) };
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
  const txId = event.pathParameters?.txId;
  if (!txId) return responder(400, { erro: 'informe o txId: GET /comprovantes/{txId}' });

  let indice;
  try {
    indice = (await dynamo.send(new GetCommand({ TableName: TABELA, Key: { txId } }))).Item;
  } catch (erro) {
    console.error('falha ao consultar o indice', txId, erro);
    return responder(503, { erro: 'indice de comprovantes indisponivel; tente de novo' });
  }
  if (!indice) return responder(404, { erro: `comprovante ${txId} nao encontrado` });

  const comprovante = await lerDoS3(txId);
  return responder(200, comprovante ?? { ...indice, parcial: true });
}
