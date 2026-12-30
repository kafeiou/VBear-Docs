FROM ubuntu:26.04

# Run Debian in non interactive mode
ENV DEBIAN_FRONTEND=noninteractive

# Configure env
ENV LANG=C.UTF-8
ENV LC_ALL=C.UTF-8
ENV JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64/
ENV JAVA_OPTIONS="-Dfile.encoding=UTF-8 -Xmx4g"
ARG JETTY_VERSION=latest
ENV JETTY_HOME=/opt/jetty

# Install packages
RUN apt-get update && apt-get upgrade -y -q && \
    apt-get -y -q --no-install-recommends install \
    vim less procps unzip wget tzdata restic openjdk-25-jdk fontconfig fonts-dejavu-core \
    ffmpeg \
    mediainfo \
    tesseract-ocr \
    tesseract-ocr-ara \
    tesseract-ocr-ces \
    tesseract-ocr-chi-sim \
    tesseract-ocr-chi-tra \
    tesseract-ocr-dan \
    tesseract-ocr-deu \
    tesseract-ocr-fin \
    tesseract-ocr-fra \
    tesseract-ocr-heb \
    tesseract-ocr-hin \
    tesseract-ocr-hun \
    tesseract-ocr-ita \
    tesseract-ocr-jpn \
    tesseract-ocr-kor \
    tesseract-ocr-lav \
    tesseract-ocr-nld \
    tesseract-ocr-nor \
    tesseract-ocr-pol \
    tesseract-ocr-por \
    tesseract-ocr-rus \
    tesseract-ocr-spa \
    tesseract-ocr-swe \
    tesseract-ocr-tha \
    tesseract-ocr-tur \
    tesseract-ocr-ukr \
    tesseract-ocr-vie \
    tesseract-ocr-sqi \
    tesseract-ocr-srp \
    tesseract-ocr-srp-latn \
    && apt-get clean && \
    rm -rf /var/lib/apt/lists/* && \
    fc-cache -f
RUN dpkg-reconfigure -f noninteractive tzdata

# Install Jetty (resolves latest Jetty 12.x stable release when JETTY_VERSION=latest)
RUN if [ "$JETTY_VERSION" = "latest" ] || [ -z "$JETTY_VERSION" ]; then \
        JETTY_VERSION=$(wget -qO- "https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-home/maven-metadata.xml" \
            | grep -oE '<version>12\.[0-9]+\.[0-9]+</version>' \
            | sed -E 's#</?version>##g' \
            | sort -V \
            | tail -n 1); \
    fi \
    && test -n "$JETTY_VERSION" \
    && echo "Installing Eclipse Jetty ${JETTY_VERSION}..." \
    && wget -nv -O /tmp/jetty.tar.gz \
        "https://repo1.maven.org/maven2/org/eclipse/jetty/jetty-home/${JETTY_VERSION}/jetty-home-${JETTY_VERSION}.tar.gz" \
    && tar xzf /tmp/jetty.tar.gz -C /opt \
    && rm -f /tmp/jetty.tar.gz \
    && mv /opt/jetty* /opt/jetty \
    && useradd jetty -U -s /bin/false \
    && chown -R jetty:jetty /opt/jetty \
    && mkdir /opt/jetty/webapps \
    && chmod +x /opt/jetty/bin/jetty.sh

EXPOSE 8080

# Install app
RUN mkdir /app && \
    cd /app && \
    java -jar /opt/jetty/start.jar --add-modules=server,http,ee10-webapp,ee10-deploy

ADD docs.xml /app/webapps/docs.xml
ADD docs-web/target/docs-web-*.war /app/webapps/docs.war
ADD docs-web/target/docs-web-*-file-importer.jar /app/tools/file-importer/file-importer.jar
ADD tools/file-importer/README.md /app/tools/file-importer/README.md
ADD docs-web/target/docs-web-*-moodle-exporter.jar /app/tools/moodle-exporter/moodle-exporter.jar
ADD tools/moodle-exporter/README.md /app/tools/moodle-exporter/README.md
ADD docs-web/target/docs-web-*-vbear-tray.jar /app/tools/workflow-tray-client/vbear-tray.jar
ADD tools/workflow-tray-client/config.properties /app/tools/workflow-tray-client/config.properties
ADD tools/workflow-tray-client/menu.txt /app/tools/workflow-tray-client/menu.txt
ADD tools/workflow-tray-client/start.bat /app/tools/workflow-tray-client/start.bat
ADD tools/workflow-tray-client/README.md /app/tools/workflow-tray-client/README.md
ADD tools/workflow-tray-client/README.zh-TW.md /app/tools/workflow-tray-client/README.zh-TW.md

WORKDIR /app

# JAVA_OPTIONS (heap size, UTF-8 encoding) and headless AWT are applied to the Jetty JVM;
# headless mode keeps PPTX/Office preview rendering working without an X11 display.
CMD ["sh", "-c", "exec java $JAVA_OPTIONS -Djava.awt.headless=true -jar /opt/jetty/start.jar"]
