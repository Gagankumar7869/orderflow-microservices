
FROM eclipse-temurin:17-jdk-jammy AS build
WORKDIR /workspace

COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && (./mvnw dependency:go-offline -B || true)

COPY src ./src
RUN ./mvnw package -DskipTests -B \
 && cp "$(ls target/*.jar | grep -v '\.original$' | head -n 1)" /workspace/app.jar


FROM eclipse-temurin:17-jre-jammy
WORKDIR /app

RUN useradd --system --create-home --uid 1001 appuser
COPY --from=build --chown=appuser:appuser /workspace/app.jar /app/app.jar

USER appuser
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
