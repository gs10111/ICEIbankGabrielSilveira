# ICEIBank — Sprints 1 a 4

Banco particionado em **três agências independentes**, cada uma responsável por uma
partição de contas (`agência = id_conta % 3`). Toda operação é carimbada com um
**relógio vetorial** (no Sprint 1 era um relógio de Lamport).

No **Sprint 3** as agências passam a **eleger uma líder** pelo algoritmo de Bully, com
heartbeat e failover automático, e nasce o **app Flutter** (`app_mobile/`): fluxo bancário
completo, painel da líder atualizado sozinho e modo **offline-first** com fila de operações
pendentes, sincronizada pelo relógio vetorial.

No **Sprint 4** as agências rodam em **containers** com estado gravado em disco de forma
atômica, e a transferência entre agências passa a ser um **Two-Phase Commit** coordenado
pela líder: reserva de fundos, decisão durável, reentrega, aborto presumido e resolução de
dúvida. As rotas internas exigem um segredo compartilhado (`x-token-interno`), e quedas
podem ser injetadas em pontos exatos do protocolo (`FALHA_2PC`).

> **A falha intencional do Sprint 1 está resolvida pelo 2PC.** Uma transferência para uma
> agência fora do ar ou para uma conta inexistente agora aborta sem mover dinheiro. O
> caminho antigo continua disponível com `"protocolo": "MENSAGERIA"`, para comparação.
> Detalhe em [Limitação conhecida](#limitação-conhecida-intencional).

Projeto da disciplina *Laboratório de Desenvolvimento de Aplicações Móveis e
Distribuídas* — PUC Minas / ICEI, Unidades U2 a U5.
Aluno: **gabriel silveira** · RA 1466316 (OFFSET **16** → portas 4016/4017/4018).

---

## Stack

| Camada | Tecnologia |
|---|---|
| Backend | Java 21 + Spring Boot 3.5.16 (Maven) |
| Frontend | React 18 + Vite |
| App mobile | Flutter 3.50 (Dart 3.14) · `http`, `hive_ce` (armazenamento local), `connectivity_plus` |
| Consenso | algoritmo de Bully, heartbeat de 3 s, timeout de 1 s (configuráveis) |
| Autenticação | JWT (jjwt) com filtro escrito à mão + BCrypt |
| Persistência | arquivo JSON por agência, gravação atômica (temporário + fsync + rename) num volume Docker |
| Transações | Two-Phase Commit: a líder do Bully coordena, as agências das contas participam |
| Nuvem local | LocalStack 2026.11.2: SNS → SQS → Lambda (Node 22) → S3 + DynamoDB; API Gateway → Lambda de consulta |
| Mensageria | RabbitMQ (CloudAMQP) via Spring AMQP — exchange *topic*, uma fila por agência |
| Log de eventos | arquivo `.jsonl`, uma linha JSON por evento |

## Arquitetura — MVC

```
controle/     Controllers e DTOs            ← traduz HTTP, nada mais
servico/      ContaService, TransferenciaService, ExtratoConsolidadoService,
              AgenciaRemota (cliente REST das outras agências),
              ServicoBully + MensageiroBully (eleição de líder — Sprint 3)
modelo/       Conta, Particionador, RelogioLamport, Carimbo, Evento   ← ZERO Spring
repositorio/  ContaRepositorio, RegistroDeEventos, RegistroDeIdempotencia
seguranca/    FiltroJwt, JwtService, credenciais
config/       AgenciaProperties, beans, carga inicial
```

O **modelo** é a única camada sem anotação de framework — por isso as regras de
negócio testam sem subir Spring. Verificação executável:

```bash
grep -r "org.springframework" agencia/src/main/java/br/pucminas/iceibank/modelo/   # vazio
```

O mesmo vocabulário vale no frontend: `modelo/` · `visao/` · `controle/`.

---

## Como executar — com Docker (recomendado)

Sobe o RabbitMQ, as 3 agências e o frontend. Antes, crie o `.env` com o segredo das
rotas internas (o compose se recusa a subir sem ele):

```bash
cp .env.example .env              # troque TOKEN_INTERNO por um valor seu
docker compose up --build
node agencia/transacoes.js        # estado das transações 2PC em cada agência (lê o .env)
```

| Endereço | O quê |
|---|---|
| http://localhost:5173 | frontend — conta **0**, senha `ana123` |
| http://localhost:4016 · 4017 · 4018 | as 3 agências |
| http://localhost:15672 | painel do RabbitMQ (`guest` / `guest`) |

```bash
docker compose ps          # estado e healthcheck de cada serviço
docker compose logs -f agencia-1
docker compose down        # para tudo
docker compose down -v     # para tudo e APAGA os dados (estado, .jsonl e filas)
```

**Não precisa de conta no CloudAMQP:** o compose sobe o próprio broker. Para usar o
CloudAMQP mesmo assim, preencha `RABBITMQ_URL` no `.env` — o compose lê esse arquivo
sozinho e nenhuma linha de código muda (12-Factor III).

**Injetar uma queda no 2PC** (Parte D do Sprint 4). Cada ponto dispara uma vez e grava um
marcador no volume. O `restart: on-failure` traz a agência de volta:

```bash
FALHA_2PC_2=coordenador-antes-de-decidir docker compose up -d agencia-2
docker compose exec agencia-2 sh -c 'rm -f /app/data/falha-*'   # rearmar
docker compose up -d agencia-2                                   # desarmar
```

Pontos: `participante-apos-votar`, `participante-antes-de-aplicar`,
`coordenador-antes-de-decidir`, `coordenador-apos-decidir`.

**Nuvem local (Parte F).** Com `LOCALSTACK_AUTH_TOKEN` e `SNS_TOPIC_ARN` no `.env`:

```bash
serverless/empacotar.sh                              # zips das duas Lambdas
docker compose --profile nuvem up -d --build         # + LocalStack em 127.0.0.1:4566
docker compose exec localstack sh /scripts/init.sh   # recursos (a cada subida do LocalStack)
curl -H "Authorization: Bearer $JWT" \
  http://localhost:4566/_aws/execute-api/iceibank/prod/comprovantes/<txId>
```

Cada decisão do 2PC entra numa **caixa de saída** (outbox) gravada junto com ela e é publicada no SNS
quando a nuvem estiver pronta; a transferência nunca espera a nuvem.

Três detalhes que a containerização exigiu, e só três:

- **`AGENCIA_URLS` aponta para nomes de serviço**, não `localhost`: dentro da rede do
  compose cada container tem o próprio `localhost`.
- **`%2F` no fim da URL do broker.** Terminar em `/` pede o vhost de nome *vazio*, e o
  RabbitMQ recusa com `NOT_ALLOWED - vhost not found`. O vhost padrão se chama `/`.
- **`127.0.0.1` nos healthchecks**, não `localhost`: dentro do container `localhost`
  resolve primeiro para `::1` (IPv6), e o nginx da imagem só escuta em IPv4.

As 3 agências são a **mesma imagem** (`iceibank/agencia:1.0.0`); muda só `AGENCIA_ID` e
a porta. Cada uma tem seu volume (`dados-agencia-N` em `/app/data`) com o
`estado-agencia-N.json` (contas, senhas, transações 2PC) e o `.jsonl`, que o relógio
vetorial relê no boot.

---

## Como executar — sem Docker

### 1. Backend — as 3 agências

A partir do Sprint 2 as agências precisam de um **broker RabbitMQ**. A URL é segredo:
crie um arquivo `.env.local` na raiz (já está no `.gitignore`) com

```
RABBITMQ_URL=amqps://usuario:senha@host.cloudamqp.com/vhost
```

ou exporte `RABBITMQ_URL` no terminal. Desde o Sprint 4 também é obrigatório o
`TOKEN_INTERNO` (no `.env`, copiado do `.env.example`). O `subir-agencias.sh` lê os dois
arquivos sozinho.

```bash
cd agencia
mvn clean package

# cada agência é o MESMO jar, identificado por variável de ambiente (12-Factor III)
export TOKEN_INTERNO=troque-este-segredo
AGENCIA_ID=0 SERVER_PORT=4016 java -jar target/iceibank-agencia-1.0.0.jar
AGENCIA_ID=1 SERVER_PORT=4017 java -jar target/iceibank-agencia-1.0.0.jar
AGENCIA_ID=2 SERVER_PORT=4018 java -jar target/iceibank-agencia-1.0.0.jar
```

Ou, com o script de conveniência, em um terminal só:

```bash
./subir-agencias.sh          # sobe as três em background
./derrubar-agencias.sh       # encerra todas
```

Cada agência cria no boot as contas de demonstração que lhe pertencem:

| Conta | Titular | Cálculo | Agência | Porta | Senha |
|---|---|---|---|---|---|
| 0 | Ana Souza | 0 mod 3 = 0 | 0 | 4016 | `ana123` |
| 1 | Bruno Lima | 1 mod 3 = 1 | 1 | 4017 | `bruno123` |
| 2 | Carla Dias | 2 mod 3 = 2 | 2 | 4018 | `carla123` |
| 3 | Diego Melo | 3 mod 3 = 0 | 0 | 4016 | `diego123` |
| 4 | Ana Souza | 4 mod 3 = 1 | 1 | 4017 | `ana123` |
| 5 | Bruno Lima | 5 mod 3 = 2 | 2 | 4018 | `bruno123` |

Ana (0 e 4) e Bruno (1 e 5) têm contas em **agências diferentes** — é o que torna o
extrato consolidado demonstrável.

### 2. Frontend

```bash
cd frontend
npm install
npm run dev        # http://localhost:5173
```

O frontend **pergunta a topologia** ao backend antes do primeiro render: lê
`totalDeAgencias` de `GET /status` (rota pública, funciona antes do login) e monta a
malha a partir dele. Só a porta de entrada — 4016 — é fixa, porque não dá para
perguntar a quem perguntar. Se a agência de entrada estiver fora do ar, sobe com o
padrão de 3 e avisa no console.

### 3. Linha do tempo unificada (Parte E)

```bash
cd agencia
java -jar target/iceibank-agencia-1.0.0.jar --mesclar-logs data
```

### 4. Eleição de líder (Sprint 3)

Cada agência convoca uma eleição ao subir; as três convergem para a de maior id no ar.

```bash
curl -s localhost:4016/bully/lider     # {"idAgencia":0,"liderAtual":2}
fuser -k 4018/tcp                      # derruba a líder; em ~7 s as outras elegem a 1
java -jar agencia/target/iceibank-agencia-1.0.0.jar --historico-lideranca agencia/data
```

### 5. App Flutter (Sprint 3)

Precisa do [Flutter SDK](https://docs.flutter.dev/get-started/install) e das agências no ar.

```bash
cd app_mobile
flutter pub get
flutter run                                         # emulador Android: o PC é 10.0.2.2
flutter run --dart-define=ICEIBANK_HOST=192.168.0.10   # celular na rede do laboratório
flutter run -d chrome                               # web: usa o host da própria página
```

O host também é editável na tela de login. Conta **0**, senha `ana123`.

- **Painel da líder**: consulta `GET /bully/lider` nas 3 agências a cada 3 s e mostra quais
  estão no ar. Atualiza sozinho num failover.
- **Offline-first**: sem conexão, depósito e saque viram **pendentes** (saldo provisório na
  tela) e sincronizam sozinhos quando a rede volta. Se a conta mudou enquanto o app estava
  offline, a agência responde **409** e o app mostra o saldo real e pede uma decisão.
- Transferência exige conexão: não entra na fila.

---

## Endpoints

| Método | Rota | Autenticação | O quê |
|---|---|---|---|
| POST | `/auth/login` | pública | devolve o JWT |
| GET | `/status` | pública | health-check: contas, eventos, relógio |
| POST | `/contas` | JWT | abre conta (rejeita se não for desta agência) |
| GET | `/contas/{id}` | JWT | consulta saldo |
| POST | `/contas/{id}/depositar` | JWT | depósito |
| POST | `/contas/{id}/sacar` | JWT | saque |
| POST | `/transferencias` | JWT | **Sprint 4** — 2PC coordenado pela líder (200 COMMIT, 422 ABORT, 503 líder fora); `"protocolo":"MENSAGERIA"` usa o caminho do Sprint 2 |
| GET | `/contas/{id}/interno` | `x-token-interno` | **interna**, leitura que o extrato consolidado faz |
| GET | `/contas/{id}/historico` | JWT | **extra 1** — eventos da conta |
| GET | `/eventos` | JWT | eventos da agência (alimenta a linha do tempo) |
| GET | `/extrato-consolidado` | JWT | **extra 3** — soma saldos entre agências |
| POST | `/contas/{id}/sincronizar` | JWT | **Sprint 3** — aplica operação feita offline se o vetor ainda for o mesmo; senão **409** com o estado atual |
| POST | `/bully/eleicao` | `x-token-interno` | **Sprint 3** — mensagem de eleição (o 200 é o "estou viva") |
| POST | `/bully/coordenador` | `x-token-interno` | **Sprint 3** — anúncio da nova líder |
| GET | `/bully/lider` | pública | **Sprint 3** — quem esta agência acha que é a líder; usada pelo heartbeat e pelo app |
| POST | `/2pc/preparar` | `x-token-interno` | **Sprint 4** — fase 1: voto SIM (reserva e grava) ou NAO |
| POST | `/2pc/decidir` | `x-token-interno` | **Sprint 4** — fase 2: aplica COMMIT ou ABORT; só da coordenadora que pediu o voto |
| POST | `/2pc/coordenar` | `x-token-interno` | **Sprint 4** — a agência que recebeu a transferência encaminha à líder |
| GET | `/2pc/status/{txId}` | `x-token-interno` | **Sprint 4** — decisão da coordenadora; desconhecida = ABORT (aborto presumido) |
| GET | `/2pc/transacoes` | `x-token-interno` | **Sprint 4** — contas com reservas, coordenações e participações (usada pelo `transacoes.js`) |

Desde o Sprint 3, toda resposta de conta traz `vetorAtual`: o app guarda junto com o saldo
e devolve em `/sincronizar`.

Idempotência (**extra 2**): envie `Idempotency-Key: <valor>` em `POST /transferencias`.
No 2PC, o txId é derivado da chave: repetir o pedido depois de um 503 devolve o
resultado real (`reenvio: true`) sem transferir de novo.

---

## Configuração (12-Factor III)

Tudo tem default de desenvolvimento no `application.yml` e é sobrescrito por ambiente:

| Variável | Default | O quê |
|---|---|---|
| `AGENCIA_ID` | `0` | identidade desta agência |
| `SERVER_PORT` | `4016` | porta HTTP |
| `AGENCIA_URLS` | `localhost:4016,4017,4018` | malha (muda em containers) |
| `AGENCIA_TOTAL` | `3` | número de agências (divisor da partição) |
| `JWT_SEGREDO` | *(dev)* | chave HMAC — **trocar em produção** |
| `JWT_VALIDADE` | `900` | validade do token, em segundos |
| `TOKEN_INTERNO` | *(sem default)* | **obrigatória** — segredo das rotas internas (Bully, 2PC, leitura interna). Vem do `.env` |
| `AGENCIA_PASTA_DADOS` | `data` | pasta do estado e do `.jsonl` (`/app/data` no container) |
| `DPC_TIMEOUT_MS` | `2000` | quanto a coordenadora espera um voto; timeout conta como NAO |
| `DPC_INTERVALO_MS` | `3000` | intervalo da reentrega de decisões e da consulta de quem está em dúvida |
| `DPC_TIMEOUT_ENCAMINHAMENTO_MS` | `15000` | quanto a agência espera a líder coordenar um pedido encaminhado |
| `FALHA_2PC` | *(vazio)* | ponto de queda injetada (no compose: `FALHA_2PC_0/1/2`) |
| `DPC_ATIVO` | `true` | `false` desliga a reentrega e a consulta periódicas (usado nos testes) |
| `SNS_TOPIC_ARN` | *(vazio)* | tópico dos comprovantes; vazio desliga a nuvem |
| `AWS_ENDPOINT_URL` | *(vazio)* | endpoint da AWS (`http://localstack:4566` no compose) |
| `AWS_REGION` | `us-east-1` | região do cliente SNS |
| `NUVEM_TIMEOUT_MS` | `2000` | prazo de cada chamada ao SNS |
| `LOCALSTACK_AUTH_TOKEN` | *(sem default)* | token do LocalStack, só no `.env` |
| `RABBITMQ_URL` | *(sem default)* | **obrigatória** — URL AMQP do broker. Sem ela a agência não sobe |
| `RABBITMQ_EXCHANGE` | `iceibank.eventos` | nome da exchange |
| `BULLY_INTERVALO_MS` | `3000` | intervalo do heartbeat que confere se a líder está viva |
| `BULLY_TIMEOUT_MS` | `1000` | quanto esperar outra agência antes de considerá-la fora do ar |
| `BULLY_ATIVO` | `true` | `false` desliga a eleição automática (usado nos testes) |

O **mesmo jar** roda como as três agências sem recompilar; o `docker-compose` só passa
`environment:`.

---

## Testes

```bash
cd agencia && mvn test        # 225 testes
cd frontend && npm test       # 17 testes (runner do Node, sem dependencia nova)
cd app_mobile && flutter test # 49 testes (unidade + widget)
cd serverless && npm test     # 15 testes das duas Lambdas (S3 e DynamoDB simulados)
```

| Suíte | Testes | O que cobre |
|---|---|---|
| `RelogioVetorialTest` | 21 | as 3 regras, comparação de vetores, concorrência (100 threads), restauração |
| `ParticionadorTest` | 5 | `id % 3`, fronteiras, entradas inválidas |
| `ContaTest` | 14 | invariantes de saldo, `BigDecimal`, concorrência, reserva (reservar, efetivar, liberar) |
| `ContaServiceTest` | 22 | casos de uso + relógio aplicado + histórico + sincronização offline |
| `TransferenciaServiceTest` | 17 | local, publicação entre agências, broker fora do ar, idempotência |
| `ConsumidorDeCreditosTest` | 6 | regra 3 no consumo, conta inexistente, partição errada |
| `ExtratoConsolidadoServiceTest` | 5 | soma local + remota, agência fora do ar, `consistente: false` |
| `EstadoDuravelTest` | 8 | gravação atômica, estado relido por outro processo, arquivo antigo tolerado |
| `ParticipanteTest` | 21 | voto e reserva, promessa em disco antes do SIM, idempotência, dúvida, bloqueio, dona da transação |
| `EventosNuvemTest` | 6 | evento publicado, falha sem propagar, nuvem desligada, tópico sem inscrição |
| `CoordenadorTest` | 21 | 3 participantes reais em rede em memória: COMMIT, ABORT, timeout, reentrega, aborto presumido, troca de líder, caixa de saída (outbox) |
| `ProtocoloControllerTest` | 4 | rotas `/2pc/*` e visão de `/2pc/transacoes` |
| `TransferenciaControllerTest` | 7 | 2PC na líder, encaminhamento, líder fora (503), modo `MENSAGERIA` |
| `RegistroDeEventosTest` | 5 | formato `.jsonl` + maior carimbo do arquivo |
| `JwtServiceTest` | 3 | algoritmo HS256 fixo, claims, token de outro emissor |
| `ContaControllerTest` | 13 | rotas, códigos HTTP, validação, `vetorAtual` e o 409 da sincronização |
| `ServicoBullyTest` | 19 | eleição, coordenador, convergência das 3, heartbeat, failover, reanúncio que desfaz duas líderes |
| `BullyControllerTest` | 5 | rotas do Bully e quem pode chamá-las |
| `HistoricoLiderancaTest` | 4 | linha do tempo de líderes, troca × reafirmação |
| `MesclarLogsTest` | 3 | pares concorrentes e causais (Sprint 2) |
| `AutenticacaoTest` | 14 | os 3 cenários da Parte F + login + rota interna + bypass do token de serviço + `/2pc` sem token |

A maioria roda **sem subir o Spring** (modelo, serviços, repositórios e ferramentas) e
termina em menos de um segundo. Só os `*ControllerTest` e `AutenticacaoTest` levantam o
contexto. O `ServicoBullyTest` liga as 3 agências por uma rede em memória, então a
"tempestade" de eleições da subida vira uma sequência determinística.

No app, os testes de widget rodam também no navegador
(`flutter test --platform chrome`) — foi assim que apareceu um defeito que só existia na web
(ver commit `e43b73f`).

No frontend, `src/modelo/agencias.test.mjs` cobre a descoberta de topologia: backend
informando outro número de agências, agência de entrada fora do ar, resposta inválida
e 503. É o teste que impede o `3` literal de voltar para o JavaScript.

---

## Limitação conhecida (intencional)

**Sprints 1 e 2:** se o destino falhasse no meio de uma transferência entre agências, o
débito já aplicado não era revertido (RESPOSTAS 8.3.2). O 2PC do Sprint 4 resolve isso. O
caminho antigo segue disponível com `"protocolo":"MENSAGERIA"`, e ainda perde dinheiro com
destino inexistente (`evidencias/sprint4/comparacao-sprint2.png`).

**Sprint 4 — o bloqueio do 2PC:** se a líder cair depois de os participantes votarem SIM,
o valor fica **reservado** até ela voltar: os participantes não podem decidir sozinhos.
Resolver exigiria outro protocolo (3PC, Paxos Commit) e está fora do escopo. Ver
`RESPOSTAS.md`, cenário 5 e 8.7.4.

---

## Documentos

- `RESPOSTAS.md` — todas as questões do roteiro, decisões de design e declaração de uso de IA
- `evidencias/sprint1/` a `sprint4/` — prints das execuções, indexados no `RESPOSTAS.md`
