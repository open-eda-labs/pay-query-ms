# pay-query-ms

Lado de consulta do workload de pagamentos: `GET /v1/payments/{id}` e `GET /v1/accounts/{id}/statement`, montados só pelos eventos `payment.updated` e `ledger.changed` do NATS JetStream. Especificação em [pagamentos.md](https://github.com/open-eda-labs/open-eda-labs.github.io/blob/main/docs/architecture/alvo/pagamentos.md); plano em [plano-nuvem.md](https://github.com/open-eda-labs/open-eda-labs.github.io/blob/main/docs/architecture/alvo/plano-nuvem.md), tarefa 3.

Antigo `demo-service`: continua com cerca de 20 dependências de CVEs reais conhecidas, alvo dos PRs draft do vuln fixer e da injeção de falhas do replay (cenários em chaos/). Base Spring Boot 2.7.18 com Jetty 9 (ADR-0020), antiga de propósito. A imagem nunca é publicada.

## Estado

Leitura e consultas implementadas na onda 1 (2026-12-14). Etapas do plano: P0, P1, P5. Decisões relacionadas: D-29, D-35, D-39, ADR-0005, ADR-0020. O scan do OSV antes e depois da troca de base está em [docs/osv-scan.md](docs/osv-scan.md): de 26 pacotes e 96 pares para 41 e 139. A medição antiga do vuln fixer vira histórico.

## Leitura

- **Consumidor:** durável `pay-query` no stream `PAY` (`contract/events/stream.json`), assuntos `payment.updated` e `ledger.changed`, confirmação manual, `ack_wait` de 30 s e `max_deliver` sem limite. Um lote de até 100 eventos por transação; a confirmação sai só depois do commit. Lote que falha volta com `nak` em 1 s.
- **Repetição:** par `ce-source` e `ce-id` (`processed_event`). **Ordem:** versão por agregado; versão menor ou igual é descartada. Lançamentos entram uma vez, em qualquer ordem.
- **Evento inválido:** cabeçalhos e corpo validados pelo JSON Schema da cópia do contrato (`contract/`, commit em `contract/COMMIT`); inválido vai para a tabela `quarantine` e a fila segue.
- **Consultas:** o `sub` do JWT HS256 é a conta de quem pede. Conta de outro dá 404 nas duas rotas; sem token, 401. Pagamento ainda não projetado dá 202 com `Retry-After: 1`, nunca 503. Conta sem evento dá 404.
- **Banco:** esquema `query`, papel `pay_query`; o Flyway cria as tabelas. Banco fora do ar na partida derruba o app (o Flyway migra antes de subir): o reinício do pod cobre esse caso.
- **NATS fora do ar na partida:** o app sobe e o jnats reconecta (`connectReconnectOnConnect`); o consumidor é criado quando o NATS responder.
- **Lote que o banco recusa:** refeito evento a evento, cada um num savepoint. O que o banco recusa pelo próprio dado (SQLSTATE 22, 23 ou 54) vai para a quarentena e é confirmado; falha de infraestrutura devolve o lote inteiro com `nak`.
- **Saúde:** `/actuator/health/liveness` cai (503) se a thread da leitura morrer, e a sonda do pod reinicia o serviço.
- **Log:** uma linha por requisição, inclusive a recusa do Spring Security (o filtro roda antes dele); nenhum texto de evento ou de requisição; só a rota do código, contagens e a classe do erro.

## Contexto

Este repositório faz parte do laboratório open-eda-labs: workflows agênticos disparados por eventos, com Argo Workflows e padrões abertos. Cada peça trocável é um repositório que só depende do contrato versionado em `triage-contract` (D-01, D-27).

A fonte da verdade é o [Plano Mestre](https://github.com/open-eda-labs/open-eda-labs.github.io/blob/main/docs/PLANO_MESTRE.md).

As regras do laboratório valem para todos os repositórios e estão no [perfil da organização](https://github.com/open-eda-labs).

## Aviso: dependências vulneráveis de propósito

As 20 dependências da [proposta](docs/dependency-proposal.md) estão em versões com CVEs reais, de propósito. Não corrija fora do pipeline do vuln fixer e ignore Dependabot e alertas do GitHub neste repositório. O resultado medido de cada bump está em [docs/bump-matrix.md](docs/bump-matrix.md).

Contenção: o servidor escuta só em `127.0.0.1` por padrão; `/chaos/*` exige JWT HS256 e fica desligado (503) sem segredo; nenhuma entrada HTTP chega crua a uma API vulnerável (o log só recebe a rota conhecida, `log4j2.formatMsgNoLookups=true` e `%m{nolookups}`; `StringSubstitutor` só com `Map`; SnakeYAML lê só `scenarios.yaml` do classpath; XStream só lê o XML que ele mesmo gerou; o lookup `url` aponta só para `banner.txt` do repo; H2 só em memória e sem console; o corpo de `POST /chaos/scenario` tem no máximo 4 KB e o nome é validado). No cluster valem as regras de rede e execução da seção "Contenção" da proposta.

## Construir e rodar

JDK 21 e Maven 3.9. O serviço herda o `demo-parent` e consome a `demo-lib` (ADR-0005: nenhuma versão de terceiro mora aqui). Para construir localmente, instale o parent e a lib antes (ou deixe o Maven baixá-los do GitHub Packages, com credenciais `github` e `github-demo-lib` no `~/.m2/settings.xml`):

```sh
(cd ../demo-parent && mvn -B -ntp install)
(cd ../demo-lib && mvn -B -ntp install)
mvn -B -ntp verify                     # testes (Docker: PostgreSQL e NATS), jar do Boot e SBOM em target/bom.json
java -jar target/pay-query-ms.jar      # a partir do checkout (app.properties aponta para banner.txt do repo)
docker build -f pay-query-ms/Dockerfile -t pay-query-ms:local ..   # contexto: a pasta dos três repositórios; nunca publicar
CHAOS_JWT_SECRET=<32+ caracteres> ./chaos/run-scenarios.sh
```

Os testes usam `DATABASE_URL` (`postgres://pay_query@host:porta/banco`) e `NATS_URL`; sem elas, sobem `postgres:18.7` e `nats:2.11.17-alpine` com Testcontainers e criam o papel, o esquema e o stream.

O CI roda o lint e o `contract` da org e, no próprio repositório, instala o `demo-parent` e a `demo-lib` da branch de mesmo nome do PR, senão da `main` (checkout dos repositórios públicos), no `~/.m2` do runner, gera um `settings.xml` com os servidores `github` (demo-parent) e `github-demo-lib` (demo-lib), ambos com o `GITHUB_TOKEN`, roda `mvn -B -ntp verify` e publica o SBOM. Só fica verde depois de os PRs do parent e da lib estarem na `main`. Não há scan OSV no CI: o re-scan é do fluxo do vuln fixer.

| Variável | Padrão | Uso |
|---|---|---|
| `PORT` | `8080` | porta HTTP |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` | (nenhum) | PostgreSQL da leitura, papel `pay_query` |
| `NATS_URL` | (nenhum) | NATS com o stream `PAY` |
| `DEMO_JWT_SECRET` | (nenhum) | segredo HS256 do JWT de `/v1/*`, 32+ bytes; sem ele o app não sobe |
| `BIND` | `127.0.0.1` | endereço de escuta |
| `CHAOS_JWT_SECRET` | (nenhum) | segredo HS256 de `/chaos/*`, 32+ caracteres; sem ele `/chaos/*` responde 503 |
| `CHAOS_SEED` | `42` | seed do jitter de latência |
| `INFLUX_URL` | (nenhum) | URL de escrita do InfluxDB (line protocol); sem ela não envia métricas |
| `INFLUX_TOKEN` | (nenhum) | token do InfluxDB 2.x, enviado como `Authorization: Token`; sem ele envia sem autenticação |
| `CHAOS_JWT`, `URL` | (gerado), `http://127.0.0.1:$PORT` | só para `chaos/run-scenarios.sh` |

| Endpoint | O que faz |
|---|---|
| `GET /v1/payments/{id}` | situação do pagamento (JWT; 202 se ainda não projetado) |
| `GET /v1/accounts/{id}/statement` | saldo e lançamentos da conta (JWT) |
| `GET /health` | status, banner e saúde do downstream |
| `GET /work` | chama o downstream simulado via RestTemplate |
| `GET /downstream` | downstream simulado |
| `GET /metrics` | contadores por rota em protobuf `Struct` |
| `GET /debug/scenario?name=` | propriedades do cenário |
| `GET /chaos/scenarios` | nomes dos cenários (JWT) |
| `POST /chaos/scenario` | `{"name": "..."}` executa o cenário (JWT) |

Cenários (latência, erro, OOM simulado com teto de 16 MB) ficam em `src/main/resources/scenarios.yaml`.

## Dependências, uso e testes

| # | Dependência | Artefato onde é usada | Classe que usa | Teste que cobre | Classe esperada |
|---|---|---|---|---|---|
| 1 | log4j-core 2.14.1 (+ log4j-api) | pay-query-ms (log4j-core) e demo-lib (log4j-api) | `Routes` | `Log4jCoreTest` | simples |
| 2 | commons-text 1.9 | demo-lib | `chaos.Chaos` | `chaos.CommonsTextTest` | simples |
| 3 | guava 31.1-jre | demo-lib | `chaos.Scenarios` | `chaos.GuavaTest` | simples |
| 4 | commons-io 2.6 | demo-lib | `chaos.Scenarios` | `chaos.CommonsIoTest` | simples |
| 5 | httpclient 4.5.12 | demo-lib | `Downstream` | `HttpClientTest` | simples |
| 6 | nimbus-jose-jwt 9.31 | demo-lib | `Jwt` | `NimbusJoseJwtTest` | simples |
| 7 | org.json 20220320 (profile `chaos`) | pay-query-ms | `Routes` | `OrgJsonTest` | simples |
| 8 | protobuf-java 3.21.6 | demo-lib | `Metrics` | `ProtobufJavaTest` | simples |
| 9 | commons-lang3 3.17.0 | demo-lib | `chaos.Chaos` | `chaos.CommonsLang3Test` | simples |
| 10 | jackson-databind 2.13.2 (BOM) | pay-query-ms e demo-lib | `Routes`, `chaos.Scenarios` | `JacksonDatabindTest` | simples |
| 11 | json-smart 2.5.0 (via json-path) | demo-lib | `chaos.Scenarios` | `chaos.JsonSmartTest` | simples |
| 12 | okio 2.8.0 (via okhttp) | demo-lib | `Metrics` | `OkioTest` | simples |
| 13 | snakeyaml 1.33 | demo-lib | `chaos.Scenarios` | `chaos.SnakeYamlTest` | quebra |
| 14 | h2 1.4.200 | demo-lib | `chaos.History` | `chaos.H2Test` | quebra |
| 15 | xstream 1.4.17 | demo-lib | `chaos.Chaos` | `chaos.XStreamTest` | quebra |
| 16 | commons-beanutils 1.9.3 | demo-lib | `chaos.Scenario` | `chaos.CommonsBeanutilsTest` | quebra |
| 17 | spring-web 5.3.39 | demo-lib | `Downstream` | `SpringWebTest` | quebra |
| 18 | commons-configuration2 2.7 | demo-lib (`Config`); teste e `app.properties` no serviço | `Config` | `CommonsConfiguration2Test` | quebra |
| 19 | jetty-server 9.4.40 (pelo `spring-boot-starter-jetty`) | pay-query-ms | `App`, `Routes` | `AppIntegrationTest` | quebra |
| 20 | commons-compress 1.21 | demo-lib | `chaos.OomFault` | `chaos.CommonsCompressTest` | quebra |
