import { test, beforeEach, afterEach, mock } from 'node:test';
import assert from 'node:assert/strict';
import { S3Client, GetObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBDocumentClient, GetCommand } from '@aws-sdk/lib-dynamodb';
import { handler } from '../consultar-comprovante/index.mjs';

const comprovante = {
  txId: 'tx-1', resultado: 'COMMIT', idOrigem: 0, idDestino: 1, valor: 100, coordenador: 2,
  decididaEm: '2026-12-06T17:00:00Z', emitidoEm: '2026-12-06T17:00:01Z', mensagem: 'Transferencia concluida.',
};
const indice = { txId: 'tx-1', resultado: 'COMMIT', valor: 100, idOrigem: 0, idDestino: 1, emitidoEm: comprovante.emitidoEm };

let s3;
let dynamo;

beforeEach(() => {
  dynamo = mock.method(DynamoDBDocumentClient.prototype, 'send', async () => ({ Item: indice }));
  s3 = mock.method(S3Client.prototype, 'send', async () => ({
    Body: { transformToString: async () => JSON.stringify(comprovante) },
  }));
});

afterEach(() => mock.restoreAll());

const pedido = (txId) => ({ httpMethod: 'GET', pathParameters: txId === undefined ? null : { txId } });

test('txId existente: 200 com o comprovante completo do S3', async () => {
  const resposta = await handler(pedido('tx-1'));

  assert.equal(resposta.statusCode, 200);
  assert.equal(resposta.headers['Content-Type'], 'application/json');
  assert.deepEqual(JSON.parse(resposta.body), comprovante);
  assert.ok(dynamo.mock.calls[0].arguments[0] instanceof GetCommand);
  assert.equal(dynamo.mock.calls[0].arguments[0].input.Key.txId, 'tx-1');
  assert.ok(s3.mock.calls[0].arguments[0] instanceof GetObjectCommand);
  assert.equal(s3.mock.calls[0].arguments[0].input.Key, 'comprovantes/tx-1.json');
});

test('txId que nao existe no indice: 404, sem ir ao S3', async () => {
  dynamo.mock.mockImplementation(async () => ({}));

  const resposta = await handler(pedido('nao-existe'));

  assert.equal(resposta.statusCode, 404);
  assert.match(JSON.parse(resposta.body).erro, /nao-existe/);
  assert.equal(s3.mock.callCount(), 0);
});

test('sem txId no caminho: 400', async () => {
  const resposta = await handler(pedido(undefined));

  assert.equal(resposta.statusCode, 400);
});

test('indice existe mas o objeto sumiu do S3: devolve o indice, marcado como parcial', async () => {
  s3.mock.mockImplementation(async () => {
    const erro = new Error('The specified key does not exist.');
    erro.name = 'NoSuchKey';
    throw erro;
  });

  const resposta = await handler(pedido('tx-1'));

  assert.equal(resposta.statusCode, 200);
  assert.deepEqual(JSON.parse(resposta.body), { ...indice, parcial: true });
});

test('DynamoDB fora do ar: 503, sem fingir que o comprovante nao existe', async () => {
  dynamo.mock.mockImplementation(async () => {
    throw new Error('connect ECONNREFUSED');
  });

  const resposta = await handler(pedido('tx-1'));

  assert.equal(resposta.statusCode, 503);
});
