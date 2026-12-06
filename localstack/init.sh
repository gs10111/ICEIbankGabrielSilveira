#!/bin/sh
set -e
CONTA=000000000000
REGIAO=us-east-1
TOPICO=arn:aws:sns:$REGIAO:$CONTA:iceibank-transferencias-concluidas
FILA=arn:aws:sqs:$REGIAO:$CONTA:comprovantes
API=iceibank

echo "Criando topico SNS, fila SQS e a inscricao entre eles..."
awslocal sqs create-queue --queue-name comprovantes >/dev/null
awslocal sns create-topic --name iceibank-transferencias-concluidas >/dev/null
awslocal sns subscribe --topic-arn $TOPICO --protocol sqs --notification-endpoint $FILA \
  --attributes RawMessageDelivery=true >/dev/null

echo "Criando bucket S3 e tabela DynamoDB..."
awslocal s3 mb s3://iceibank-comprovantes >/dev/null
awslocal dynamodb create-table --table-name comprovantes \
  --attribute-definitions AttributeName=txId,AttributeType=S \
  --key-schema AttributeName=txId,KeyType=HASH \
  --billing-mode PAY_PER_REQUEST >/dev/null

echo "Criando o papel (IAM) e as funcoes Lambda..."
awslocal iam create-role --role-name lambda-role \
  --assume-role-policy-document '{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"Service":"lambda.amazonaws.com"},"Action":"sts:AssumeRole"}]}' >/dev/null
criar_funcao() {
  awslocal lambda create-function --function-name "$1" --runtime nodejs22.x --handler index.handler \
    --role arn:aws:iam::$CONTA:role/lambda-role --zip-file "fileb:///serverless/$1.zip" \
    --environment "Variables={$2}" >/dev/null
  awslocal lambda wait function-active-v2 --function-name "$1"
}
criar_funcao gerar-comprovante "BUCKET=iceibank-comprovantes,TABELA=comprovantes"
criar_funcao consultar-comprovante "BUCKET=iceibank-comprovantes,TABELA=comprovantes,JWT_SEGREDO=${JWT_SEGREDO:?JWT_SEGREDO ausente no container}"

echo "Ligando a fila a gerar-comprovante..."
awslocal lambda create-event-source-mapping --function-name gerar-comprovante --event-source-arn $FILA \
  --batch-size 5 --function-response-types ReportBatchItemFailures >/dev/null

echo "Expondo consultar-comprovante no API Gateway (GET /comprovantes/{txId})..."
awslocal apigateway create-rest-api --name iceibank-comprovantes --tags _custom_id_=$API >/dev/null
RAIZ=$(awslocal apigateway get-resources --rest-api-id $API --query 'items[?path==`/`].id' --output text)
RECURSO=$(awslocal apigateway create-resource --rest-api-id $API --parent-id "$RAIZ" --path-part comprovantes --query id --output text)
POR_TX=$(awslocal apigateway create-resource --rest-api-id $API --parent-id "$RECURSO" --path-part '{txId}' --query id --output text)
awslocal apigateway put-method --rest-api-id $API --resource-id "$POR_TX" --http-method GET \
  --authorization-type NONE --request-parameters method.request.path.txId=true >/dev/null
awslocal apigateway put-integration --rest-api-id $API --resource-id "$POR_TX" --http-method GET \
  --type AWS_PROXY --integration-http-method POST \
  --uri arn:aws:apigateway:$REGIAO:lambda:path/2015-03-31/functions/arn:aws:lambda:$REGIAO:$CONTA:function:consultar-comprovante/invocations >/dev/null
awslocal lambda add-permission --function-name consultar-comprovante --statement-id api-gateway \
  --action lambda:InvokeFunction --principal apigateway.amazonaws.com \
  --source-arn "arn:aws:execute-api:$REGIAO:$CONTA:$API/*/GET/comprovantes/*" >/dev/null
awslocal apigateway create-deployment --rest-api-id $API --stage-name prod >/dev/null

echo "Pronto. Consulta (com o JWT da agencia): http://localhost:4566/_aws/execute-api/$API/prod/comprovantes/<txId>"
