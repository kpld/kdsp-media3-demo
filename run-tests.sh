#!/usr/bin/env bash
# Run the JVM unit tests for the KDSP Media3 demo.
#
# Why not `gradle testDebugUnitTest`: Gradle's test worker dies at startup
# on this VM (SuiteTestClassProcessor NPE, resultProcessor null) before
# running any test — an environment issue, not a test issue. This script
# runs the same compiled test classes directly with JUnitCore.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME=~/opt/jdk-17
export PATH="$JAVA_HOME/bin:$PATH"
export GRADLE_OPTS=-Xmx512m

~/opt/gradle-8.7/bin/gradle printTestClasspath --offline \
    -I ~/opt/gradle-local-init.gradle --no-daemon -q

CP=$(paste -sd: /tmp/test-cp.txt)
java -Xmx256m -cp "$CP" org.junit.runner.JUnitCore \
    demo.kdsp.media3.KdspFrameParserTest \
    demo.kdsp.media3.KdspExtractorTest \
    demo.kdsp.media3.KdspDataSourceTest \
    demo.kdsp.media3.KdspRealInputTest
