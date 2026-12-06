import { test, beforeEach, afterEach, mock } from 'node:test';
import assert from 'node:assert/strict';
import { S3Client, PutObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBDocumentClient, PutCommand } from '@aws-sdk/lib-dynamodb';
import { ConditionalCheckFailedException } from '@aws-sdk/client-dynamodb';
import { handler } from '../gerar-comprovante/index.mjs';

let s3;
let dynamo;

beforeEach(() => {
  s3 = mock.method(S3Client.prototype, 'send', async () => ({}));
  dynamo = mock.method(DynamoDBDocumentClient.prototype, 'send', async () => ({}));
});

afterEach(() => mock.restoreAll());

const evento = (txId, resultado = 'COMMIT') => ({
  txId, resultado, idOrigem: 0, idDestino: 1, valor: 100, coordenador: 2, decididaEm: '2026-12-06T17:00:00Z',
});
const mensagem = (id, corpo) => ({ messageId: id, body: JSON.stringify(corpo) });

test('grava o comprovante no S3 e o indice no DynamoDB, sem falhas no lote', async () => {
  const resposta = await handler({ Records: [mensagem('m1', evento('tx-1'))] });

  assert.deepEqual(resposta, { batchItemFailures: [] });
  const put = s3.mock.calls[0].arguments[0];
  assert.ok(put instanceof PutObjectCommand);
  assert.equal(put.input.Key, 'comprovantes/tx-1.json');
  assert.equal(JSON.parse(put.input.Body).mensagem, 'Transferencia concluida.');
  const indice = dynamo.mock.calls[0].arguments[0];
  assert.ok(indice instanceof PutCommand);
  assert.equal(indice.input.Item.txId, 'tx-1');
  assert.equal(indice.input.ConditionExpression, 'attribute_not_exists(txId)');
});

test('ABORT gera comprovante de transferencia nao realizada', async () => {
  await handler({ Records: [mensagem('m1', evento('tx-2', 'ABORT'))] });

  assert.equal(JSON.parse(s3.mock.calls[0].arguments[0].input.Body).mensagem, 'Transferencia nao realizada.');
});

test('mensagem embrulhada pelo SNS (sem raw delivery) e desembrulhada', async () => {
  await handler({ Records: [mensagem('m1', { Type: 'Notification', Message: JSON.stringify(evento('tx-3')) })] });

  assert.equal(s3.mock.calls[0].arguments[0].input.Key, 'comprovantes/tx-3.json');
});

test('a mesma mensagem entregue de novo nao conta como falha: o indice ja existe', async () => {
  dynamo.mock.mockImplementation(async () => {
    throw new ConditionalCheckFailedException({ message: 'The conditional request failed', $metadata: {} });
  });

  const resposta = await handler({ Records: [mensagem('m1', evento('tx-1'))] });

  assert.deepEqual(resposta, { batchItemFailures: [] });
});

test('so a mensagem que falhou volta para a fila, as outras do lote seguem', async () => {
  s3.mock.mockImplementation(async (comando) => {
    if (comando.input.Key === 'comprovantes/tx-ruim.json') throw new Error('S3 fora do ar');
    return {};
  });

  const resposta = await handler({
    Records: [mensagem('m1', evento('tx-a')), mensagem('m2', evento('tx-ruim')), { messageId: 'm3', body: '{nao e json' }],
  });

  assert.deepEqual(resposta, { batchItemFailures: [{ itemIdentifier: 'm2' }, { itemIdentifier: 'm3' }] });
  assert.equal(dynamo.mock.callCount(), 1);
});
