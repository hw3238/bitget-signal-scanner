## 📉 v1.6.6 — 손절폭·추천 레버리지 기준 원복 (v1.6.2 값으로)

사용자 요청: "손절폭 축소도 똑같이 이전처럼 해줘"

- **기본 손절폭 원복** — `STOP_WIDTH` 상한 **1H 3.5% · 4H 4.5%**(하한 0.3%), `STOP_ATR_CAP` **1H 1.8 · 4H 2.2**.
  v1.6.4에서 1H 2.5% · 4H 3.5%(ATR 1.5/1.8)로 조였던 값을 v1.6.2 값으로 되돌렸습니다. 손익비 1.5R·목표가 양수 규칙은 그대로.
- **COTA 추천 레버리지도 이전 기준** — 손절 도달 손실 상한 40% → **80%**(`SAFE_STOP_MULTIPLE = 80`, 청산 안전마진 `floor(80 / 손절폭)`).
  같은 손절폭이면 추천 배율이 v1.6.2 수준으로 다시 올라갑니다(예: 손절 3% → 최대 26x).
- **그대로 유지** — 🤖 자동매매 감시 중 시그널 무조건 노출 · 🛡 50% 반익절 뒤 비트겟 거래소 SL 본절가 재설정 · 코인 전용(주식 선물 없음).

### 검증
`npm run build` · `check:stops` ALL PASS · `check:autotrade` 359건 · `check:armed` 29건 · `check:cockpit` 57건 · `check:calc` 49건 ·
`check:surge` 93건 · `check:native` 5종 122건 · `check:settings` 18건 · `features-check` 57건

- 웹: https://hw3238.github.io/bitget-signal-scanner/
- APK: versionCode 21 · versionName 1.6.6
