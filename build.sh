#!/bin/sh
# Compile into ./out (needs Java 17+). Downloads the MySQL JDBC driver into lib/ the first time.
set -e
JAR=lib/mysql-connector-j-9.1.0.jar
if [ ! -f "$JAR" ]; then
  mkdir -p lib
  curl -fL -o "$JAR" https://repo1.maven.org/maven2/com/mysql/mysql-connector-j/9.1.0/mysql-connector-j-9.1.0.jar
fi
rm -rf out && mkdir out
javac -cp "$JAR" -d out $(find src test -name '*.java')
echo "Built. Run API:   java -cp out:$JAR library.ApiServer"
echo "       Run tests: java -cp out:$JAR library.Tests"
