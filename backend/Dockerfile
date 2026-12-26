# The search model. Fixed versions, checked by fingerprint, downloaded once and then cached.
FROM scratch AS model
ADD --chmod=644 --checksum=sha256:f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193 https://huggingface.co/Xenova/multilingual-e5-small/resolve/761b726dd34fb83930e26aab4e9ac3899aa1fa78/onnx/model_quantized.onnx /model.onnx
ADD --chmod=644 --checksum=sha256:0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39 https://huggingface.co/intfloat/multilingual-e5-small/resolve/614241f622f53c4eeff9890bdc4f31cfecc418b3/tokenizer.json /tokenizer.json

FROM maven:3-eclipse-temurin-25 AS build
WORKDIR /src
COPY --from=model / /model
COPY backend/pom.xml .
RUN mvn -q -B dependency:go-offline
COPY backend/src src
RUN mvn -q -B -o package -DskipTests || mvn -q -B package -DskipTests

FROM eclipse-temurin:25-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-eng tesseract-ocr-hin poppler-utils curl \
 && rm -rf /var/lib/apt/lists/* && useradd -u 1000 -o -m app 2>/dev/null; mkdir -p /data/files /jobs && chown -R 1000 /data /jobs
WORKDIR /app
COPY --from=build /src/target/app.jar app.jar
COPY --from=model / model
COPY prompts prompts
USER 1000
CMD ["java","--enable-native-access=ALL-UNNAMED","-XX:MaxRAMPercentage=60","-jar","app.jar"]
