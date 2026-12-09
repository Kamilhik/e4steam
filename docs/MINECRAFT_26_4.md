# Minecraft 26.4 / Fabric

EN: Fabric 26.4 support is part of this main multi-version source tree. The shared core remains under common (core/common for Premium); src/minecraft26.4 contains only API adapters replacing the corresponding shared Java files for this build. Existing version source sets and release files remain available.

RU: Поддержка Fabric 26.4 включена в общую кодовую базу main. Общий код находится в common (core/common для Premium); src/minecraft26.4 содержит только адаптеры API, заменяющие соответствующие общие Java-файлы при сборке 26.4. Исходники и готовые файлы прежних версий сохранены.

Run Gradle with Java 21; run Minecraft with Java 25. Fabric API for 26.4 is required.

Free: ./gradlew -Pmod_version=0.3.9-26.4.1 -I mc264.init.gradle :fabric:modernRemapJar :common:test

Premium (from repository root, replace /absolute/repo and /absolute/output):

./core/gradlew -p core -Pmod_version=0.3.9-26.4.1 -I /absolute/repo/matrix.init.gradle -I /absolute/repo/core/mc264.init.gradle -De4steam.premium.home=/absolute/repo -De4steam.premium.output=/absolute/output -De4steam.premium.version=0.1.3-26.4.1 :fabric:modernRemapJar :common:test

Tested on Windows with real Fabric 26.4: free and Premium clients joined the anonymous dedicated server using both a personal address and the d-...steam address. Player UUID matched the launcher identity. These tests used one computer. WAN, NeoForge gameplay, voice and world transfers were not repeated for 26.4. The first server startup lost Steam connectivity; all four joins passed after restarting it. Vanilla whitelist was explicitly disabled in the isolated test server.

Only Fabric 26.4 is a new download in this release. Previously published files for older Minecraft versions keep their original version numbers and hashes. Existing Premium keys remain valid; install one Premium JAR instead of free e4steam.
