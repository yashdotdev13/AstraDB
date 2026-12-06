# Stage 1: Build AstraDB using Java 21 and Maven
FROM maven:3.9.9-eclipse-temurin-21 AS builder

WORKDIR /workspace

COPY . .

RUN chmod +x mvnw && ./mvnw -B -pl astra-node -am clean package -DskipTests

# Stage 2: Run AstraDB using a lightweight Java 21 runtime
FROM eclipse-temurin:21-jdk

WORKDIR /app

# Create persistent storage directories
RUN mkdir -p /var/lib/astradb/sql-db \
    /var/lib/astradb/sql-wal \
    /var/lib/astradb/raft \
    /var/lib/astradb/raft-snapshots \
    && useradd --system --uid 10001 --create-home astradb \
    && chown -R astradb:astradb /var/lib/astradb /app

# Copy executable Spring Boot JAR
COPY --from=builder /workspace/astra-node/target/astra-node-0.1.0-alpha.1.jar /app/astradb.jar

# Application configuration
ENV SERVER_PORT=8081 \
    ASTRA_SQL_STORAGE_DATABASE_PATH=/var/lib/astradb/sql-db \
    ASTRA_SQL_STORAGE_WAL_PATH=/var/lib/astradb/sql-wal/astra.wal \
    ASTRA_RAFT_STORAGE_PATH=/var/lib/astradb/raft \
    ASTRA_RAFT_SNAPSHOT_STORAGE_PATH=/var/lib/astradb/raft-snapshots

EXPOSE 8081

USER astradb

ENTRYPOINT ["java", "-jar", "/app/astradb.jar"]
