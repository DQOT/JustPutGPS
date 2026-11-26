# JustPutGPS

폰으로 위치를 기록해 두고, 카메라로 찍어 Lightroom에서 내보낸 JPG에 그 위치를 넣는 안드로이드 앱. RawGeoTag(v1.4)의 후속.

> **English summary.** JustPutGPS logs your phone's location with little battery (fused provider,
> Wi-Fi/cell accuracy by default, batched fixes; optional GPS mode) and writes it into JPEGs from a
> camera without GPS, matched by capture time. Share photos to the app or point it at a folder such
> as `Download/Quick Share`; it edits the EXIF in place without re-encoding. Plain Android SDK, no
> Google Play services, no network access. The UI is in Korean.

## 만든 이유

- TZ 카메라는 촬영 시간만 기록하고 위치는 기록 안 함
- 예전 방식: Geo Tracker로 GPX 기록, RawGeoTag로 RW2에 위치 기록. 앱 두 개, 파일 옮기기, 배터리 소모가 불편
- 이제 기록과 태깅을 폰 앱 하나로 처리하고, 결과물인 JPG에 바로 넣음

## 사용 흐름

1. 외출할 때 빠른 설정 타일 "위치 기록"을 켬
2. 태블릿에서 Lightroom 보정, JPG로 내보내기
3. 태블릿에서 폰으로 Quick Share 전송
4. 폰에서 받은 사진을 공유 메뉴의 "JustPutGPS로 위치 넣기"로 보내거나, 앱에서 "폴더 처리" (Pixel의 Quick Share 수신 폴더: `Download/Quick Share`)

## 기록 모드

| 모드 | 소스 | 간격 | 정확도 | 배터리 |
|---|---|---|---|---|
| 균형 (기본) | Fused, Wi-Fi와 기지국 위주 | 3분, 50m 이상 움직였을 때만 | 약 100m | 적음 |
| GPS (옵션) | Fused, GPS 사용 | 30초, 15m 이상 움직였을 때만 | 수 m | 많음 |

- 위치를 칩에 모았다가 한꺼번에 받음(균형 15분, GPS 5분). 그 사이 CPU가 잠들 수 있음
- 위치마다 그 시점 폰의 시간대를 같이 저장. 해외에서 찍은 사진도 시간대를 맞춰 매칭
- Google Play 서비스 없이 플랫폼 `LocationManager.FUSED_PROVIDER` 사용 (Android 12 이상)

## 매칭 규칙

- 촬영 시간: EXIF `DateTimeOriginal`. `OffsetTimeOriginal`이 있으면 그 시간대 사용, 없으면 그 무렵 기록된 폰 시간대 사용
- 앞뒤 기록이 둘 다 최대 간격(기본 30분) 안이면 시간 비율로 보간
- 앞뒤 기록이 300m 안에 있으면 12시간까지 "머무름"으로 보고 태그 (움직이지 않으면 기록이 안 쌓이므로)
- 한쪽만 최대 간격 안이면 가까운 쪽 위치 사용
- 이미 위치가 있는 사진은 건너뜀 (옵션으로 덮어쓰기)
- 시간 보정(분): 카메라 시간대 설정이 틀렸을 때 수동으로 더함

## 사진 쓰기 방식

- 폴더 처리: 선택한 폴더(예: `Download/Quick Share`)의 JPG를 제자리에서 수정. 하위 폴더는 안 봄
- 공유로 받기: 제자리 수정을 먼저 시도, 쓰기 권한이 없으면 `Pictures/JustPutGPS`에 위치를 넣은 사본 저장
- 쓰는 태그: `GPSVersionID`, `GPSLatitude(Ref)`, `GPSLongitude(Ref)`, `GPSDateStamp`, `GPSTimeStamp`

## 권한

| 권한 | 용도 |
|---|---|
| 정확한 위치 | 기록. 대략적인 위치만 허용하면 수 km 오차 |
| 위치 "항상 허용" (선택) | 타일만으로 기록 시작, 재부팅이나 업데이트 뒤 켜져 있던 기록 자동 재개. 권한일 뿐이고 기록은 켰을 때만 함 |
| 알림 | 기록 중 알림 (포그라운드 서비스) |

## 기록 보관

- 보관 기간: 3개월, 1년(기본), 무제한 중 선택. 지난 기록은 하루 한 번 자동 삭제
- 기간을 줄이면 지난 기록을 바로 지움. 지울 기록이 있으면 개수를 보여주고 확인받음
- 기록 전체 삭제 버튼: 지우기 전 확인 창에서 GPX 내보내기 가능
- 용량: 지점당 약 50바이트. 균형 모드 1년에 약 2-10MB
- 가져온 GPX도 보관 기간이 지나면 같이 지워짐
- 앱 데이터는 Google 백업에서 제외 (`allowBackup=false`)

## 빌드

- Gradle 없이 JDK와 Android SDK 도구로 빌드. PocketSpot과 같은 방식
- 도구 위치: `JAVA_HOME`, `ANDROID_HOME` 또는 `../android-build-tools`

```sh
./build.sh            # build/JustPutGPS.apk
./build.sh install    # 빌드 후 adb install
```

- 첫 빌드 때 `keys/release.jks` 생성 (git 제외). 업데이트는 같은 키로 서명해야 함

## 구조

| 파일 | 역할 |
|---|---|
| `LocationService` | 위치 기록 포그라운드 서비스, 모드별 요청 설정 |
| `LoggingTile` | 빠른 설정 타일 |
| `TrackDb` | SQLite 위치 저장 (UTC 시간 기준, 중복 무시) |
| `Matcher` | 시간으로 위치 찾기 (보간, 머무름, 근접) |
| `Tagger` | EXIF 읽기와 쓰기, 폴더 처리, 사본 저장 |
| `Gpx` | GPX 내보내기와 가져오기 |
| `ResumeReceiver` | 재부팅, 업데이트 뒤 기록 재개 ("항상 허용"일 때만) |
| `MainActivity` | 화면 하나 (코드로 구성한 뷰) |

## 남은 일

- Pixel 9 Pro (Android 17, SDK 37)에서 확인함: 균형 모드 기록 시작, 시작 직후 첫 위치 저장, 공유로 받은 JPG 제자리 태그, 기록 없는 시간대 사진 건너뜀, Lightroom Android 내보내기 JPG 태그 (`OffsetTimeOriginal` 사용, XMP 유지), 업데이트 뒤 "항상 허용" 없으면 기록 꺼짐 처리
- 아직 확인 안 함: 타일, GPS 모드 전환, 폴더 처리, 보관 기간과 전체 삭제 화면, "항상 허용" 상태의 재부팅과 업데이트 뒤 자동 재개, 하루 배터리 소모
- Quick Share 폴더 자동 감시 (새 JPG가 들어오면 자동 태그, 알림)
- 매칭 결과 미리보기 (지도와 목록)
