# Sprint 4 em diagramas: o fluxo do 2PC, das falhas e da nuvem

Diagramas feitos em Excalidraw, a partir do código da `main`. Cada arquivo `.excalidraw` abre e
pode ser editado em [excalidraw.com](https://excalidraw.com) (menu ☰ → *Open*) ou no VS Code com a
extensão *Excalidraw*. O `iceibank-sprint4-tudo.excalidraw` tem os 11 diagramas num quadro só, um
por moldura. Os `.png` são as mesmas imagens, prontas para slide.

| # | Diagrama | Arquivo |
|---|---|---|
| 1 | Arquitetura: quem conversa com quem | `01-arquitetura` |
| 2 | Classes e quem chama quem | `02-classes` |
| 3 | Sequência: COMMIT (caminho feliz) | `03-seq-commit` |
| 4 | Sequência: ABORT | `04-seq-abort` |
| 5 | Sequência: participante cai depois de votar | `05-seq-falha-participante` |
| 6 | Sequência: coordenadora cai antes de decidir (bloqueio e aborto presumido) | `06-seq-bloqueio` |
| 7 | Sequência: coordenadora cai depois de decidir (reentrega) + idempotência | `07-seq-reentrega` |
| 8 | Sequência: outbox e comprovante na nuvem | `08-seq-outbox-nuvem` |
| 9 | Sequência: consulta do comprovante pela API | `09-seq-consulta-api` |
| 10 | Fluxo do `FiltroJwt` (rotas internas) | `10-token-interno` |
| 11 | Máquinas de estado, saldos e o que vai para o disco | `11-estados` |

---

## A ideia em um parágrafo

Até o Sprint 3, uma transferência entre agências debitava numa e mandava o crédito pela fila. Se
o crédito falhasse, o débito já tinha acontecido. No Sprint 4, a transferência passa pelo
**Two-Phase Commit**. A agência **líder** (eleita pelo Bully) é a **coordenadora**. Ela pede às
agências donas das contas um **voto**. Para votar SIM, a agência de origem **reserva** o dinheiro e
grava a promessa em disco. Só com todos os SIM a coordenadora grava **COMMIT**. Com qualquer NÃO,
ou sem resposta, grava **ABORT**. Depois ela entrega a decisão, e cada agência efetiva ou desfaz a
reserva. Tudo o que importa é gravado **antes** do passo seguinte. Por isso uma queda em qualquer
ponto termina sempre num estado coerente: a soma dos saldos não muda.

## As classes (diagrama 2)

| Classe | Papel | Onde |
|---|---|---|
| `TransferenciaController` | recebe `POST /transferencias`. Se esta agência é a líder, chama o `Coordenador`. Se não, encaminha para `/2pc/coordenar` da líder. Também atende `GET /2pc/status/{txId}` | `controle/TransferenciaController.java:46`, `:59`, `:71`, `:80` |
| `Coordenador` | fase 1 (votos em paralelo), decisão durável e fase 2. Também recupera ao reiniciar, reentrega decisões e publica comprovantes | `transacao/Coordenador.java:56` |
| `Participante` | `preparar` (valida, reserva, grava, vota), `decidir` (aplica) e `resolverEmDuvida` (consulta a coordenadora) | `transacao/Participante.java:49`, `:91`, `:129` |
| `ProtocoloController` | expõe `/2pc/preparar`, `/2pc/decidir` e `/2pc/transacoes` | `controle/ProtocoloController.java` |
| `MensageiroDpc` | cliente HTTP entre agências, sempre com `x-token-interno`. Timeout de 2 s no protocolo e 15 s no encaminhamento | `transacao/MensageiroDpc.java` |
| `AgendaDoProtocolo` | a cada `DPC_INTERVALO_MS` (3 s) roda as três tarefas de fundo | `transacao/AgendaDoProtocolo.java:31` |
| `EstadoDuravel` | um JSON por agência com contas, credenciais, coordenações e participações. `alterar()` muda e grava | `repositorio/EstadoDuravel.java:94`, `:132` |
| `EventosNuvem` | confere se o tópico SNS tem inscrição e publica o evento | `nuvem/EventosNuvem.java:45`, `:60` |
| `InjetorDeFalhas` | derruba a agência num ponto escolhido (`FALHA_2PC`), uma vez só | `transacao/InjetorDeFalhas.java` |
| `FiltroJwt` | rotas internas exigem o token interno, as demais exigem JWT. O caminho é normalizado antes | `seguranca/FiltroJwt.java:36`, `:43` |

## Como ler cada cenário

### 3. COMMIT
1. O cliente chama a agência 0. Ela não é líder e encaminha à 2 (`TransferenciaController.java:71`).
2. A coordenadora grava `Coordenacao PREPARANDO` e pede os votos em paralelo (`Coordenador.java:64-80`).
3. A agência 0 (débito) checa se a conta é dela, se existe e se o **disponível** cobre o valor.
   Então faz `reservar(100)` e grava `PREPARADO` **antes de responder** (`Participante.java:55-78`).
4. Todos votaram SIM, então ela grava `DECIDIDA(COMMIT)` (`Coordenador.java:83-88`). **A partir daqui a transferência
   vai acontecer, mesmo que alguém caia.**
5. Na fase 2, o débito faz `efetivarReserva` e o crédito faz `depositar` (`Participante.java:187`). A coordenadora marca
   `CONCLUIDA` quando os dois confirmam.

### 4. ABORT
Um voto NÃO basta, seja por saldo insuficiente, conta inexistente, conta de outra agência ou falta
de resposta em 2 s (`Coordenador.java:167`). O ABORT libera a reserva de quem tinha reservado
(`liberarReserva`). O saldo nunca mudou, e a resposta é **422** com os motivos.

### 5. Participante cai depois de votar
A agência 0 grava o voto e cai antes de responder (`Participante.java:85`). A coordenadora não
recebe o voto e decide ABORT. Ao voltar, a agência 0 encontra no disco um `PREPARADO` com reserva.
É uma transação **em dúvida**. A cada 3 s ela pergunta à coordenadora (`GET /2pc/status`), recebe
ABORT e libera a reserva. Os logs mostram `2PC_RESOLVIDA_POR_CONSULTA` e depois `2PC_ABORT_APLICADO`.

### 6. Coordenadora cai antes de decidir: o bloqueio
Este é **o limite do 2PC**. Os dois participantes votaram SIM e a coordenadora sumiu antes de
gravar a decisão (`Coordenador.java:81`). Um participante não pode decidir sozinho. Se abortasse,
a coordenadora poderia ter decidido COMMIT, e o outro lado receberia o dinheiro. Então o dinheiro
fica **reservado**, e o log mostra `2PC_BLOQUEADA_AGUARDANDO_COORDENADOR` (`Participante.java:162`).

O Bully elege a agência 1, e transferências novas continuam. Mas a 1 **não pode** decidir essa
transação, porque o voto foi prometido à 2 (`Participante.java:56-62`, teste `novaLiderNaoSequestraATransacao`).

Quando a 2 volta, `recuperar()` (`Coordenador.java:108`) transforma toda coordenação ainda
`PREPARANDO` em ABORT. Esse é o **aborto presumido**: se não há decisão gravada, ninguém pode ter
recebido COMMIT, então abortar é seguro. Uma transação que ela nem conhece também responde ABORT
(`statusDe`, `:96`).

### 7. Coordenadora cai depois de decidir + idempotência
A decisão COMMIT já estava gravada (`Coordenador.java:90`). Ao voltar, `recuperar()` não toca nela,
e `reentregarPendentes()` (`:144`) entrega a quem ainda não confirmou.

O cliente recebeu 503, mas repete o pedido com a **mesma `Idempotency-Key`**. O `txId` é um UUID
derivado de conta + chave (`txIdPara`, `:269`), então o pedido cai na mesma transação.
`repetida()` (`:214`) devolve o resultado gravado com `reenvio: true` e **não transfere duas vezes**.

### 8. Outbox e nuvem
A pendência de publicar o comprovante não é uma fila à parte. Ela é o campo `comprovantePublicado =
false` da **mesma** `Coordenacao` gravada com a decisão. Logo, se a decisão existe, o evento
também existe. A cada 3 s, `publicarComprovantesPendentes()` (`Coordenador.java:123`) pergunta se o
tópico SNS tem inscrição. Se tem, publica e marca como publicado.

Com o LocalStack fora do ar, nada quebra: a transferência já foi respondida, e o evento espera.
Na nuvem, SNS → SQS → Lambda `gerar-comprovante` grava no S3 e no DynamoDB com
`attribute_not_exists(txId)` (`serverless/gerar-comprovante/index.mjs:47`). Assim, uma mensagem
repetida não duplica nada.

### 9. Consulta do comprovante
A Lambda `consultar-comprovante` confere o JWT da agência: HS256 com o mesmo segredo e
comparação em tempo constante (`index.mjs:29`). Depois consulta o índice no DynamoDB e só devolve o
comprovante se a conta do token é **origem ou destino**. Os casos possíveis:
- **401:** sem token ou token inválido (`:51`).
- **404:** não é a dona, ou o comprovante não existe. É a mesma resposta nos dois casos, para não
  revelar que a transação existe (`:63`).
- **200:** comprovante entregue.

### 10. Rotas internas
`/2pc/*` e as mensagens do Bully só aceitam quem envia `x-token-interno` igual ao `TOKEN_INTERNO`
do `.env`. O compose nem sobe sem ele (`docker-compose.yml:35`). O caminho é normalizado antes
(`FiltroJwt.java:36`), então `/2pc;x=1/transacoes` não escapa da regra (teste em
`AutenticacaoTest.java:226`).

### 11. Durabilidade
`EstadoDuravel.salvar()` (`:132`) faz três passos:
1. escreve tudo num `.tmp`;
2. força o disco com `fsync` (`canal.force`, `:143`);
3. troca os arquivos com um `rename` atômico (`:145`).

Se a agência cair no meio, o arquivo antigo continua inteiro (teste `temporarioPelaMetadeEhIgnorado`).

## Onde estão os testes de cada cenário

| Cenário | Testes |
|---|---|
| COMMIT / ABORT | `CoordenadorTest.commit`, `abortPorSaldo`, `destinoInexistenteNaoPerdeDinheiro` · `ParticipanteTest.debitoComSaldoVotaSimEReserva`, `debitoSemSaldoVotaNao`, `abortLiberaReserva` |
| Voto durável antes de responder | `ParticipanteTest.promessaDuravelAntesDeResponder`, `EstadoDuravelTest.participacaoEReservaSobrevivemJuntas` |
| Participante fora / em dúvida | `CoordenadorTest.participanteForaNaVotacao` · `ParticipanteTest.resolvePorConsulta`, `bloqueadoSemCoordenador`, `coordenadorAindaDecidindo` |
| Coordenadora cai | `CoordenadorTest.abortoPresumido`, `decisaoGravadaSobreviveAQueda`, `reentregaCompletaOCommit`, `desconhecidaEhAbort` |
| Troca de líder | `CoordenadorTest.novaLiderNaoSequestraATransacao` · `ParticipanteTest.outraCoordenadoraRecebeNao`, `commitDeOutraRecusado` |
| Idempotência | `CoordenadorTest.mesmaChaveNaoTransfereDuasVezes`, `mesmaChaveOutraOperacao` · `ParticipanteTest.preparoIdempotente`, `decisaoIdempotente` |
| Outbox | `CoordenadorTest.decisaoEntraNaCaixaEPublica`, `nuvemForaFicaPendente`, `quedaEntreDecidirEPublicar`, `naoRepublica` |
| Persistência | `EstadoDuravelTest.sobreviveAoReinicio`, `naoDeixaTemporario`, `temporarioPelaMetadeEhIgnorado` |

## Perguntas que o professor pode fazer

1. **Por que o 2PC bloqueia?** Depois de votar SIM, o participante prometeu que consegue
   efetivar. Ele não sabe se a coordenadora decidiu COMMIT ou ABORT. Decidir sozinho pode quebrar a
   atomicidade, então ele espera e mantém a reserva (diagrama 6).
2. **O que é aborto presumido?** Se a coordenadora não tem decisão gravada, ela responde ABORT.
   Isso é seguro porque um COMMIT sempre é gravado **antes** de ser enviado a alguém.
3. **Qual é o ponto sem volta?** A gravação de `DECIDIDA(COMMIT)` em disco na coordenadora
   (`Coordenador.java:84`).
4. **Por que reservar em vez de debitar na fase 1?** Para que o ABORT seja só liberar a reserva,
   sem estornar nada. E para o dinheiro prometido não poder ser gasto em outro saque: tudo olha
   o **disponível**.
5. **E se a resposta do voto se perder?** A coordenadora conta como NÃO depois de 2 s e aborta. O
   participante que tinha votado SIM resolve consultando a coordenadora (diagrama 5).
6. **E se a decisão se perder no caminho?** Ela está gravada. A `AgendaDoProtocolo` reentrega
   a cada 3 s, e o participante também pergunta. `decidir` é idempotente: só aplica o que ainda
   está `PREPARADO`.
7. **Por que a nova líder não termina a transação em dúvida?** Só a coordenadora que pediu o voto
   sabe se decidiu. Se outra decidisse, poderiam existir duas decisões diferentes.
8. **Como evitam transferir duas vezes?** Com a `Idempotency-Key`. O `txId` é derivado dela, e o
   pedido repetido devolve o resultado gravado (diagrama 7).
9. **Por que a nuvem não está no caminho crítico?** O cliente recebe a resposta logo após a
   decisão. O comprovante sai depois pela caixa de saída. Com o LocalStack fora, a transferência
   funciona igual.
10. **O que é o padrão outbox aqui?** A pendência de publicar é gravada **junto** com a decisão
    (mesmo registro e mesmo fsync). Isso evita o problema de "gravei a decisão mas caí antes de
    publicar".
11. **E se o SNS entregar a mesma mensagem duas vezes?** A Lambda usa `attribute_not_exists(txId)`
    no DynamoDB e sobrescreve o mesmo objeto no S3, então o resultado é o mesmo (idempotente).
12. **Como garantem que o arquivo de estado não corrompe?** Escrevem num `.tmp`, fazem `fsync` e
    `rename` atômico (diagrama 11).
13. **O que impede um cliente de chamar `/2pc/decidir` direto?** O `FiltroJwt` exige
    `x-token-interno`. O JWT de usuário não serve para isso, e nem o caminho disfarçado com `;x=1`.
14. **Diferença para 3PC ou Saga?** O 3PC acrescenta uma fase de pré-commit para reduzir o bloqueio,
    mas falha com partição de rede. A Saga não bloqueia: ela aplica cada passo e desfaz com
    compensações, e por isso abre mão do isolamento. O projeto escolheu 2PC com reserva e
    **assume** o bloqueio, que aparece na demonstração.
15. **Como provam que nada se perdeu?** `node agencia/transacoes.js` soma os saldos das 3 agências
    e as reservas. Depois de cada cenário a soma é 3700.00 e as reservas, 0.00 (prints em
    `evidencias/sprint4/`).
