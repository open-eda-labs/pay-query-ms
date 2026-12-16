# Constrói o pay-query-ms. A imagem nunca é publicada (pagamentos.md, contenção).
# Contexto: a pasta com demo-parent, demo-lib e pay-query-ms lado a lado, porque parent e lib
# não são lidos do GitHub Packages sem token:
#   docker build -f pay-query-ms/Dockerfile -t pay-query-ms:local .
FROM maven:3.9.11-eclipse-temurin-21@sha256:6fdc855a6ed81d288ca7ca37ac6ff5e9308b612485c0801d70b25a858c83d237 AS build
WORKDIR /src
COPY demo-parent demo-parent
COPY demo-lib demo-lib
COPY pay-query-ms pay-query-ms
RUN mvn -B -ntp -q -f demo-parent install \
 && mvn -B -ntp -q -f demo-lib install -DskipTests \
 && mvn -B -ntp -q -f pay-query-ms package -DskipTests

FROM eclipse-temurin:21-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b
COPY --from=build /src/pay-query-ms/target/pay-query-ms.jar /app/pay-query-ms.jar
# app.properties lê o banner pelo caminho absoluto do build (lookup url, alvo #18 do vuln fixer).
COPY --from=build /src/pay-query-ms/src/main/resources/banner.txt /src/pay-query-ms/src/main/resources/banner.txt
USER 10001
# No contêiner o isolamento é a rede do pod, não o loopback.
ENV BIND=0.0.0.0
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/pay-query-ms.jar"]
