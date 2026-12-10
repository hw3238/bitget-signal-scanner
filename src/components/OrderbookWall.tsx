import { useMemo, useState } from 'react';
import type { ScanState } from '../hooks/useScanner';
import { useBookSymbols, useOrderBook, useMarketTickers } from '../hooks/useMarketIntel';
import { bookScale, imbalanceNote, type BookSummary } from '../engine/marketIntel';
import { fmtPct, fmtPrice } from '../lib/format';
import { CoinLogo } from './CoinLogo';

const LEVELS = [8, 12, 20] as const;

function usdShort(value: number): string {
  if (value >= 1_000_000) return `$${(value / 1_000_000).toFixed(2)}M`;
  if (value >= 1_000) return `$${(value / 1_000).toFixed(1)}K`;
  return `$${value.toFixed(0)}`;
}

function BookRow({
  price,
  size,
  usd,
  max,
  side,
  decimals,
}: {
  price: number;
  size: number;
  usd: number;
  max: number;
  side: 'bid' | 'ask';
  decimals?: number;
}) {
  return (
    <div className={`intel-book-row ${side}`}>
      <i className="intel-book-depth" style={{ width: `${Math.min(100, (usd / (max || 1)) * 100)}%` }} />
      <span className="intel-book-price">{fmtPrice(price, decimals)}</span>
      <span>{size >= 1000 ? size.toFixed(0) : size.toFixed(size >= 1 ? 2 : 4)}</span>
      <span className="muted">{usdShort(usd)}</span>
    </div>
  );
}

export function OrderbookWall({ state, initialSymbol }: { state: ScanState; initialSymbol?: string }) {
  const fallback = useMarketTickers(state.tickers.length ? 0 : 60);
  const tickers = state.tickers.length ? state.tickers : fallback.tickers;
  const symbols = useBookSymbols(tickers, 30);
  const [symbol, setSymbol] = useState(initialSymbol ?? 'BTCUSDT');
  const [levels, setLevels] = useState<(typeof LEVELS)[number]>(12);
  const book = useOrderBook(symbol, tickers, levels);

  const decimals = useMemo(() => {
    const contract = state.contracts.find((c) => c.symbol === symbol);
    return contract?.decimals;
  }, [state.contracts, symbol]);

  const asks = book.book?.asks.slice(0, levels) ?? [];
  const bids = book.book?.bids.slice(0, levels) ?? [];
  const max = Math.max(bookScale(asks), bookScale(bids));
  const summary: BookSummary | null = book.summary;
  const longPct = summary ? Math.round(((summary.imbalance + 1) / 2) * 100) : 50;

  return (
    <div className="intel-page" data-intel-walls>
      <section className="intel-hero">
        <div className="intel-hero-top">
          <div>
            <span className="intel-eyebrow">BITGET INTELLIGENCE · ORDERBOOK DEPTH</span>
            <h2>오더북 벽 · 호가 불균형</h2>
            <p>상위 호가의 실제 잔량(USDT)으로 매수·매도 벽과 뎁스 불균형을 실시간으로 보여 줍니다.</p>
          </div>
          <div className="intel-hero-metric">
            <b className={book.change24h >= 0 ? 'up' : 'down'}>{fmtPrice(book.price, decimals)}</b>
            <span className={book.change24h >= 0 ? 'up' : 'down'}>{fmtPct(book.change24h, 2)}</span>
          </div>
        </div>

        <div className="intel-toolbar" style={{ marginTop: 12 }}>
          <div className="intel-seg" role="group" aria-label="호가 단수">
            {LEVELS.map((n) => (
              <button key={n} type="button" className={levels === n ? 'on' : ''} onClick={() => setLevels(n)}>
                {n}호가
              </button>
            ))}
          </div>
          <span className={`intel-countdown`} style={{ marginLeft: 'auto' }}>
            <i />
            {book.status === 'live'
              ? '실시간'
              : book.status === 'ready'
                ? '2초 폴링'
                : book.status === 'loading'
                  ? '연결 중'
                  : book.status === 'error'
                    ? '오프라인'
                    : '대기'}
          </span>
        </div>

        <div className="intel-book-symbols" role="tablist" aria-label="종목 선택">
          {symbols.slice(0, 12).map((s) => (
            <button
              key={s.symbol}
              type="button"
              role="tab"
              aria-selected={symbol === s.symbol}
              className={`intel-sym-chip ${symbol === s.symbol ? 'on' : ''}`}
              onClick={() => setSymbol(s.symbol)}
            >
              {s.base}
            </button>
          ))}
        </div>
      </section>

      {book.error && book.status === 'error' && <div className="intel-alert">⚠️ {book.error}</div>}

      <section className="intel-panel intel-book-panel">
        <div className="intel-book-head">
          <div className="intel-book-title">
            <CoinLogo base={book.base} asset="crypto" size={30} />
            <div>
              <b>{book.base} / USDT</b>
              <small>비트겟 USDT-M · {book.status === 'live' ? '실시간 호가' : 'REST 스냅숏'}</small>
            </div>
          </div>
          <div className="intel-book-imbalance">
            <span className="up">매수 {longPct}%</span>
            <span className="down">매도 {100 - longPct}%</span>
          </div>
        </div>

        <div className={`intel-bias-bar ${longPct < 50 ? 'short' : ''}`} aria-hidden>
          <i style={{ width: `${longPct}%` }} />
        </div>

        <div className="intel-book" style={{ marginTop: 10 }}>
          {[...asks].reverse().map((l) => (
            <BookRow key={`a${l.price}`} price={l.price} size={l.size} usd={l.usd} max={max} side="ask" decimals={decimals} />
          ))}

          <div className="intel-book-mid">
            <span>{fmtPrice(summary?.mid ?? book.price, decimals)}</span>
            <span className="muted" style={{ fontSize: 11, fontWeight: 700 }}>
              스프레드 {(summary?.spreadPct ?? 0).toFixed(3)}%
            </span>
          </div>

          {bids.map((l) => (
            <BookRow key={`b${l.price}`} price={l.price} size={l.size} usd={l.usd} max={max} side="bid" decimals={decimals} />
          ))}
        </div>
      </section>

      <section className="intel-panel">
        <div className="intel-panel-head">
          <b>뎁스 요약</b>
          <span className="muted">상위 {levels}호가</span>
        </div>
        <div className="intel-stat-row">
          <div className="intel-stat">
            <span>매수 잔량</span>
            <b className="up">{usdShort(summary?.bidUsd ?? 0)}</b>
          </div>
          <div className="intel-stat">
            <span>매도 잔량</span>
            <b className="down">{usdShort(summary?.askUsd ?? 0)}</b>
          </div>
          <div className="intel-stat">
            <span>불균형</span>
            <b className={(summary?.imbalance ?? 0) >= 0 ? 'up' : 'down'}>
              {(summary?.imbalance ?? 0) >= 0 ? '+' : ''}
              {Math.round((summary?.imbalance ?? 0) * 100)}%
            </b>
          </div>
        </div>
        <p className="intel-note">{imbalanceNote(summary?.imbalance ?? 0)}</p>

        {summary?.topWall ? (
          <div className="intel-wall" data-book-wall>
            <span className={`intel-tag ${summary.topWall.side === 'bid' ? 'long' : 'short'}`}>
              {summary.topWall.side === 'bid' ? '매수 벽' : '매도 벽'}
            </span>
            <b>{fmtPrice(summary.topWall.price, decimals)}</b>
            <span className="muted">
              잔량 {usdShort(summary.topWall.usd)} · 평균의 {summary.topWall.ratio}배
            </span>
          </div>
        ) : (
          <p className="intel-note muted">뚜렷한 대량 벽이 없습니다 — 잔량이 고르게 분포합니다.</p>
        )}
      </section>

      <div className="feed-note">
        비트겟 실시간 호가 스트림과 REST 50호가 스냅숏을 합쳐 그립니다. 잔량은 코인 수량 그대로입니다. 벽은
        체결을 보장하지 않습니다.
      </div>
    </div>
  );
}
