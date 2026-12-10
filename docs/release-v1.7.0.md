## COTA v1.7.0 — OKX 터미널 UI·19도구를 비트겟 v2 실데이터로 이식

OKX 판 **v1.1.2** 의 화면·아이콘·도구를 비트겟 앱에 옮기고, 마켓 데이터만 **비트겟 v2 USDT-M 선물**로 다시 붙였습니다.
비트겟 COTA 의 핵심(코인 전용 · 7대 매매기법 · 손절폭 1H 3.5%/4H 4.5% · 기법별 조기 손절 · 반익절 본절 SL ·
모멘텀 반전 익절/트레일링 · 감시 시그널 강제 노출 · 알트 50종 탭 · Supabase 계정/자동매매 설정)은 그대로입니다.

### 🖥 화면
- 딥 블랙(#07080A) + 네온 라임(#B8FF00) **프로 트레이딩 터미널** 테마 · 글래스 카드 · `tabular-nums` · 미니 캔들 · 오더북 뎁스 바 · 롱숏 편향 배지
- 새 아이콘(매트 블랙 + 네온 라임 펄스) — 웹 파비콘·PWA 아이콘·안드로이드 적응형 `mipmap-*` 동일 적용

### 🧰 메뉴 19도구 (6종 정리)
- 제거: Propr 5K 터보 · 차트 도플갱어 · 키맞추기 레이더 · 김프 & 송금 레이더 · 수수료 & 페이백 계산기 · 포지션 사이징 계산기
- 신규/이식: **롱숏 심리 레이더** · **펀딩비 차익 레이더** · **오더북 벽** · **OI·거래량 스파이크** · **전 종목 히트맵** · **나만의 백테스트 랩** · **실시간 포지션 관제탑** · **고점 숏 탐지기**

### 🔌 비트겟 v2 실연동 (가짜 값 0)
`tickers` · `candles`+`history-candles`(300봉 페이지네이션) · `current-fund-rate` · `account-long-short` · `position-long-short` ·
`merge-depth` · `fills` · 미결제약정(티커 `holdingAmount`). 비트겟이 롱숏 통계를 주지 않는 종목(ADA·PEPE·DOGE 등)만 `추정` 라벨로 표시합니다.

### 🛡 전수 점검 패치 5종
1. 토큰화 주식·ETF·원자재 누출 0(`isRwa` + 이름 필터)
2. 포지션 관제탑 대기 TP/SL 트리거 누락 방지(`orders-plan-pending` 병합)
3. 펀딩 연환산 중복 곱 금지(8h 환산 × 3 × 365, 정산 주기는 거래소 값)
4. 도구 진입 시 맨 위 · 허브 복귀 시 이전 위치 · 탭 전환 시 맨 위
5. 버전 안내 `v1.7.0` · 칩 19개 · 거래소 배지 중복 제거 · 기록 `실현 Nx 합산 수익률`

### 📱 APK (versionCode 23)
- `bitgetPartialTp`(50% 반익절) · `bitgetMoveStopToBreakeven`(본절 SL 이동) 네이티브 브리지 추가
- 패키지명 `com.hw3238.bitgetscanner` · 기존 설치본 위에 덮어쓰기 설치(같은 debug 인증서)
- 웹은 Capacitor `server.url` 로 최신 배포본을 불러오므로 웹 변경은 이 APK로 즉시 반영됩니다.

### ✅ 검증
`check:intel` 131 · `check:autotrade` 386 · `check:auth` 82 · `check:alerts` 79 · `check:surge` 93 · `check:innovations` 80 ·
`check:cockpit` 57 · `check:journal` 44 · `check:exchange` 45 · `check:armed` 29 · `check:adoption` 23 · `check:settings` 18 ·
`check:stops` · `check:native` 5+12 · `check:alt` 15 · `features-check`(390px 실브라우저 19도구) 75
