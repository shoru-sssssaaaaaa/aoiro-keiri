FROM gradle:8.14-jdk21 AS build
WORKDIR /app
COPY . .
RUN gradle installDist --no-daemon -q

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/build/install/aoiro-keiri-backend /app
RUN mkdir -p /data/receipts
ENV RECEIPT_DIR=/data/receipts
EXPOSE 8080
CMD ["/app/bin/aoiro-keiri-backend"]
