<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo-dark.svg">
    <img src="docs/assets/logo-light.svg" alt="Weft" height="100">
  </picture>
</p>

<p align="center">
  <b>Paper 플러그인은 그대로, 틱은 절반 이하로.</b><br>
  Paper 1.21.4를 고쳐 만든 마인크래프트 서버
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Minecraft-1.21.4-e5481f?style=flat-square" alt="Minecraft 1.21.4">
  <img src="https://img.shields.io/badge/Java-21-59636e?style=flat-square" alt="Java 21">
  <a href="LICENSE.md"><img src="https://img.shields.io/badge/license-GPL--3.0-59636e?style=flat-square" alt="GPL-3.0"></a>
  <img src="https://img.shields.io/badge/status-in_development-59636e?style=flat-square" alt="In development">
</p>

<p align="center">
  <a href="#시작하기">시작하기</a> ·
  <a href="docs/benchmarks.md">측정값</a> ·
  <a href="docs/compatibility.md">호환성</a> ·
  <a href="docs/options.md">옵션</a> ·
  <a href="docs/status.md">개발 상태</a>
</p>

<br>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/tick-dark.svg">
    <img src="docs/assets/tick-light.svg" alt="평균 틱 시간. 흩어진 20명: Paper 35.0 ms, Weft 14.9 ms. 마을에 모인 100명: 25.2 ms, 10.8 ms. 로비 약 100명: 8.9 ms, 4.2 ms." width="760">
  </picture>
</p>

<p align="center">
  <sub>같은 월드, 같은 봇, 같은 Java 옵션으로 2~3번씩 돌린 평균입니다. <a href="docs/benchmarks.md">잰 방법과 모든 수치</a></sub>
</p>

> [!WARNING]
> 아직 개발 중이고 실제 사람이 많은 서버에서는 시험하지 못했습니다. 쓰기 전에 월드를 꼭 백업하세요. Weft는 임시 이름입니다.

## 특징

- **플러그인을 고칠 필요가 없습니다.** 일반 Paper 플러그인을 그대로 넣으면 됩니다. 플러그인 코드는 Paper처럼 메인 스레드에서만 실행됩니다.
- **스레드 하나로도 빠릅니다.** Paper가 틱마다 헛하는 일을 없앴습니다. 같은 시험에서 서버 전체 CPU 사용량도 37\~43% 줄었습니다.
- **Paper와 비교해 확인했습니다.** 같은 장면을 돌려 월드 상태를 910번 비교했고 모두 같았습니다. 무작위 틱과 자연 스폰은 난수를 다르게 뽑아서, 확률이 같은지 통계로 따로 비교했습니다. [자세히](docs/compatibility.md)
- **하나씩 끌 수 있습니다.** 의심스러운 최적화는 `-Dweft.<이름>=false`로 끄고, `-Dweft.all=false`로 전부 끕니다.

메인 틱을 여러 코어가 나눠 계산하는 것이 다음 목표입니다. 이 브랜치에 들어 있지만 기본으로는 꺼져 있습니다(`-Dweft.areas=true`). [개발 상태](docs/status.md)

## 시작하기

여기는 다음 버전을 검토하는 `next` 브랜치입니다. 받을 수 있는 jar는 아직 없어서 직접 빌드해야 합니다. Git과 Java 21이 필요합니다.

```sh
git clone -b next https://github.com/jayden0903/weft.git
cd weft
./gradlew applyAllPatches
./gradlew createMojmapPaperclipJar
```

`weft-server/build/libs/`에 생긴 jar를 Paper의 jar 대신 쓰면 됩니다.

<details>
<summary>시험 돌리기</summary>

<br>

```sh
./gradlew test                    # Paper의 시험과 Weft의 시험
./gradlew :weft-server:weftTest   # Weft의 시험만
```

</details>

## 문서

| 문서 | 내용 |
|---|---|
| [측정값](docs/benchmarks.md) | Paper와 비교한 모든 수치, 잰 방법, Weft가 못한 점 |
| [호환성](docs/compatibility.md) | Paper와 무엇이 똑같고 무엇이 다른지 |
| [옵션](docs/options.md) | 최적화 끄기, 더 빨리 켜기, 가상 서버 설정, 월드 파일 크기 |
| [개발 상태](docs/status.md) | 만드는 중인 기능과 브랜치 |

버그나 안 되는 플러그인을 찾으면 [이슈](https://github.com/jayden0903/weft/issues)로 알려 주세요.

## 라이선스

[Paper](https://github.com/PaperMC/Paper)를 바탕으로 만들었고, Paper에서 물려받은 GPL-3.0입니다. [LICENSE.md](LICENSE.md)를 보세요.
