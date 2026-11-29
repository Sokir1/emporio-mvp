# Emporio · imagen de la aplicación Spring Boot.
# El contexto de build es la RAÍZ del repositorio, no Backend/:
# el pom de Backend declara ../Frontend como recurso y necesita esa ruta relativa.
#   docker build -f Backend/Dockerfile -t emporio-app:1.0.0 .

# ---------- Etapa 1: compilación ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src

# Primero solo el pom: si las dependencias no cambian, Docker reutiliza esta
# capa y los builds siguientes no vuelven a descargar medio Maven Central.
COPY Backend/pom.xml Backend/pom.xml
RUN mvn -B -ntp -f Backend/pom.xml dependency:go-offline

# Se replica la estructura del repositorio para respetar ../Frontend del pom.
COPY Backend/src Backend/src
COPY Frontend Frontend
RUN mvn -B -ntp -f Backend/pom.xml -Dmaven.test.skip=true package

# ---------- Etapa 2: ejecución ----------
FROM eclipse-temurin:21-jre-alpine AS runtime

# La aplicación corre como usuario sin privilegios.
RUN addgroup -S emporio && adduser -S -G emporio emporio

WORKDIR /app
COPY --from=build --chown=emporio:emporio /src/Backend/target/emporio-*.jar /app/app.jar

# APP_HOST debe ser 0.0.0.0 dentro del contenedor: application.properties usa
# 127.0.0.1 por defecto y entonces el puerto publicado no respondería.
ENV APP_HOST=0.0.0.0
ENV APP_PORT=8080
# JAVA_TOOL_OPTIONS lo aplica la JVM antes del comando de arranque: el heap
# máximo queda en 70 % de la RAM del contenedor (compose limita `app` a 512m),
# en lugar del 25 % que usaría la JVM si ignorara el límite del contenedor.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70.0"
ENV JAVA_OPTS="-XX:InitialRAMPercentage=25.0 -XX:+ExitOnOutOfMemoryError"

USER emporio
EXPOSE 8080

# Actuator está en el build y /actuator/health es público: responde 200 con
# {"status":"UP"} cuando la aplicación y la base están operativas.
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 \
    CMD wget -q -O /dev/null "http://127.0.0.1:8080/actuator/health" || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
