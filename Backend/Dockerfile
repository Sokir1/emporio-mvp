# Emporio · imagen de la aplicación Spring Boot.
# El contexto de build es la RAÍZ del repositorio, no Backend/:
# el pom de Backend declara ../Frontend como recurso y necesita esa ruta relativa.
#   docker build -f Backend/Dockerfile -t emporio-app:3.0.0 .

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
# JAVA_TOOL_OPTIONS lo aplica la JVM antes del comando de arranque y concentra
# todo el dimensionado de memoria. Con `mem_limit: 512m` en compose, el 35 % son
# ~179 MB de heap; el otro 65 % cubre Metaspace, code cache, pilas de hilos y las
# estructuras del recolector. Medido en el smoke de RC1: ~388 MiB de RSS reales
# (76 % del límite). Con el 70 % anterior la JVM comprometía ~284 MB de heap y el
# contenedor quedaba en ~505 MiB (98 %): al borde del OOM kill.
# Los topes de Metaspace y code cache impiden que el JIT y las clases generadas
# se coman el margen que el contenedor no puede recuperar.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=35.0 -XX:InitialRAMPercentage=10.0 -XX:MaxMetaspaceSize=160m -XX:ReservedCodeCacheSize=64m"
# JAVA_OPTS queda solo con opciones que no dependen del tamaño: si repitiera
# -XX:MaxRAMPercentage, la línea de comandos gana sobre JAVA_TOOL_OPTIONS y el
# límite del contenedor dejaría de respetarse.
ENV JAVA_OPTS="-XX:+ExitOnOutOfMemoryError"

USER emporio
EXPOSE 8080

# Actuator está en el build y /actuator/health es público: responde 200 con
# {"status":"UP"} cuando la aplicación y la base están operativas.
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 \
    CMD wget -q -O /dev/null "http://127.0.0.1:8080/actuator/health" || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
