# Scan do OSV antes e depois da base Spring Boot 2.7.18

Registro da tarefa 3 da onda 1 (ADR-0020). A base medida do vuln fixer muda: a medição de `agent-workflows/docs/fix-measurement.md` (16 de 26 pacotes) vira histórico.

## Como foi medido

- 2026-12-14, 2026-12-15 e 2026-12-16, OSV-Scanner 2.3.3 (binário do release do GitHub, SHA-256 `777b4bb7ddd10bdcc8a1aa398d37d05e91e866e7586f9cff3fca2f72b8153033`, conferido com o `osv-scanner_SHA256SUMS`).
- Comando, o mesmo do vuln fixer: `osv-scanner scan source --data-source native -L target/bom.json --format json`, sobre o SBOM do `mvn verify` (CycloneDX, árvore resolvida pelo Maven, sem escopo de teste).
- Antes: `pay-query-ms` no commit `7e2f437` (só o nome trocado), com `demo-parent` 1.0.0 e `demo-lib` 1.0.0 da `main`.
- Depois: `pay-query-ms` com o Actuator da revisão (2026-12-16), `demo-parent` 2.0.0 (`b42c185`), `demo-lib` 2.0.0 (`7f7e7a7`), todos na branch `claude/loving-brown-z49c0z`.

## Resultado

| Medida | Antes | Depois |
|---|---|---|
| Componentes no SBOM | 55 | 117 |
| Pacotes com aviso | 26 | 41 |
| Pares (aviso, pacote) | 96 | 139 |

A medição antiga do fixer contou 95 pares nos mesmos 26 pacotes; o par a mais no "antes" vem da base do OSV, que cresceu desde 2026-11-15.

Os 26 pacotes de antes continuam na mesma versão e com os mesmos avisos: nenhuma dependência existente foi atualizada. Os 43 pares a mais são todos de pacotes novos. Entram 15 pacotes, todos trazidos pelos starters do Boot (web, security, Actuator) e pelo driver do PostgreSQL. Vários só têm correção aberta no Boot 3.x ou 4.x, que é o alvo (ADR-0020).

## Pacotes novos

| Pacote | Avisos |
|---|---|
| `io.micrometer:micrometer-core@1.9.17` | 1: GHSA-g3pr-3p32-fp23 |
| `net.i2p.crypto:eddsa@0.3.0` | 1: GHSA-p53j-g8pw-4w5f |
| `org.eclipse.jetty:jetty-servlets@9.4.40.v20210413` | 3: GHSA-3gh6-v5v9-6v9j, GHSA-gwcr-j4wh-j3cq, GHSA-j26w-f9rq-mr2q |
| `org.eclipse.jetty:jetty-webapp@9.4.40.v20210413` | 1: GHSA-vjv5-gp2w-65vm |
| `org.eclipse.jetty:jetty-xml@9.4.40.v20210413` | 1: GHSA-58qw-p7qm-5rvh |
| `org.postgresql:postgresql@42.3.8` | 2: GHSA-24rp-q3w6-vc56, GHSA-98qh-xjc8-98pq |
| `org.springframework.boot:spring-boot-autoconfigure@2.7.18` | 1: GHSA-ggg2-9786-hwc8 |
| `org.springframework.boot:spring-boot-starter-actuator@2.7.18` | 1: GHSA-mgvc-8q2h-5pgc |
| `org.springframework.boot:spring-boot@2.7.18` | 2: GHSA-rc42-6c7j-7h5r, GHSA-wwpq-f5c3-7hvx |
| `org.springframework.security:spring-security-core@5.7.11` | 3: GHSA-f3jh-qvm4-mg39, GHSA-q3v6-hm2v-pw99, GHSA-vxf7-qj7q-83fh |
| `org.springframework.security:spring-security-crypto@5.7.11` | 1: GHSA-mg83-c7gq-rv5c |
| `org.springframework.security:spring-security-web@5.7.11` | 4: GHSA-293q-567p-wmwq, GHSA-c4q5-6c82-3qpw, GHSA-mf92-479x-3373, GHSA-x2r2-rvhq-2mqv |
| `org.springframework:spring-context@5.3.39` | 2: GHSA-4gc7-5j7h-4qph, GHSA-4wp7-92pw-q264 |
| `org.springframework:spring-expression@5.3.39` | 4: GHSA-775g-4xr8-78h8, GHSA-9f52-rjqv-25qv, GHSA-r5w3-xv2f-j59q, GHSA-wxpp-56q6-5pcg |
| `org.springframework:spring-webmvc@5.3.39` | 16: GHSA-3chg-m5w7-qfv5, GHSA-4773-3jfm-qmx3, GHSA-6hcq-hmm3-jj3c, GHSA-6p4f-wcwh-5vvm, GHSA-72pg-x5f8-j25j, GHSA-957g-f97v-vppc, GHSA-cjpg-rgq5-fr37, GHSA-cx7f-g6mp-7hqm, GHSA-g5vr-rgqm-vf78, GHSA-h3qp-gqrc-q736, GHSA-mq64-j8f9-9gcj, GHSA-pc63-qcmh-9cmg, GHSA-r936-gwx5-v52f, GHSA-w3c8-7r8f-9jp8, GHSA-wg35-8jpf-2xv3, GHSA-x23c-287f-qqv5 |

## Pacotes de antes

| Pacote | Avisos antes | Avisos depois |
|---|---|---|
| `com.fasterxml.jackson.core:jackson-core@2.13.2` | 3 | 3 |
| `com.fasterxml.jackson.core:jackson-databind@2.13.2` | 14 | 14 |
| `com.google.guava:guava@31.1-jre` | 3 | 3 |
| `com.google.protobuf:protobuf-java@3.21.6` | 4 | 4 |
| `com.h2database:h2@1.4.200` | 4 | 4 |
| `com.nimbusds:nimbus-jose-jwt@9.31` | 2 | 2 |
| `com.squareup.okio:okio@2.8.0` | 1 | 1 |
| `com.thoughtworks.xstream:xstream@1.4.17` | 18 | 18 |
| `commons-beanutils:commons-beanutils@1.9.3` | 3 | 3 |
| `commons-io:commons-io@2.6` | 2 | 2 |
| `net.minidev:json-smart@2.5.0` | 1 | 1 |
| `org.apache.commons:commons-compress@1.21` | 2 | 2 |
| `org.apache.commons:commons-configuration2@2.7` | 4 | 4 |
| `org.apache.commons:commons-lang3@3.17.0` | 1 | 1 |
| `org.apache.commons:commons-text@1.9` | 1 | 1 |
| `org.apache.httpcomponents:httpclient@4.5.12` | 1 | 1 |
| `org.apache.logging.log4j:log4j-api@2.14.1` | 1 | 1 |
| `org.apache.logging.log4j:log4j-core@2.14.1` | 8 | 8 |
| `org.eclipse.jetty:jetty-http@9.4.40.v20210413` | 5 | 5 |
| `org.eclipse.jetty:jetty-security@9.4.40.v20210413` | 1 | 1 |
| `org.eclipse.jetty:jetty-server@9.4.40.v20210413` | 6 | 6 |
| `org.jetbrains.kotlin:kotlin-stdlib@1.4.10` | 2 | 2 |
| `org.json:json@20220320` | 3 | 3 |
| `org.springframework:spring-core@5.3.39` | 2 | 2 |
| `org.springframework:spring-web@5.3.39` | 3 | 3 |
| `org.yaml:snakeyaml@1.33` | 1 | 1 |
