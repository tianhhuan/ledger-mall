#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
m2_repo="${MAVEN_REPO_LOCAL:-${HOME}/.m2/repository}"
core_version="${ADMINPLATFORM_VERSION:-1.8.0-SNAPSHOT}"
core_testkit_jar="${CORE_TESTKIT_JAR:-$m2_repo/io/adminplatform/core-testkit/$core_version/core-testkit-$core_version.jar}"

[[ -f "$core_testkit_jar" ]] || {
  printf 'Missing core-testkit artifact: %s\n' "$core_testkit_jar" >&2
  exit 1
}

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

cat > "$tmp_dir/pom.xml" <<EOF
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>io.ledgermall</groupId>
  <artifactId>openapi-tool-runner</artifactId>
  <version>0.0.1</version>
  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>io.adminplatform</groupId>
        <artifactId>core-bom</artifactId>
        <version>${core_version}</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.adminplatform</groupId>
      <artifactId>core-testkit</artifactId>
    </dependency>
  </dependencies>
</project>
EOF

cp_file="$tmp_dir/classpath.txt"
mvn -B -q -f "$tmp_dir/pom.xml" dependency:build-classpath -Dmdep.outputFile="$cp_file"
classpath="$core_testkit_jar:$(cat "$cp_file")"

input_yaml="$repo_root/contracts/mall-core.yaml"
output_json="$repo_root/backend/mall-extension/src/main/resources/META-INF/contracts/mall-core.json"
merged_yaml="$repo_root/contracts/generated/merged-openapi.yaml"

java -cp "$classpath" io.adminplatform.testkit.openapi.OpenApiTool yaml-to-json "$input_yaml" "$output_json"
java -cp "$classpath" io.adminplatform.testkit.openapi.OpenApiTool merge-yaml "$merged_yaml" --base-classpath "$input_yaml"
