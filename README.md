# Weft

여러 CPU 코어가 메인 틱의 계산을 나눠 하는 Paper 1.21.4 포크입니다. 플러그인은 Paper와 똑같이 메인 스레드에서 실행됩니다.

Weft는 임시 이름입니다. 아직 Paper에서 바뀐 동작은 없습니다.

## 빌드

```sh
./gradlew applyAllPatches
./gradlew createMojmapPaperclipJar
```

결과는 `weft-server/build/libs/`에 생깁니다. Gradle 실행에 필요한 Java 21은 자동으로 받습니다.

## 라이선스

Paper에서 물려받은 GPL-3.0입니다.
