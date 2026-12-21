.PHONY: jar gradle clean

# Manual javac build (needs NEOFORGE_LIBS pointing at a NeoForge server's
# libraries/ folder; see tools/build-manual.sh). Jar lands in dist/.
jar:
	./tools/build-manual.sh

# Standard Gradle build. Jar lands in build/libs/.
gradle:
	./gradlew build

clean:
	rm -rf build-manual build dist
