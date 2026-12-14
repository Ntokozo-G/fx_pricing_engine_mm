import { useState } from 'react'
import type { EngineData, LpQuote } from '../types'

const PIP_SIZE: Record<string, number> = {
  'EUR/USD': 0.0001,
  'GBP/USD': 0.0001,
  'USD/JPY': 0.01,
  'USD/ZAR': 0.0001,
}

const fmtPx = (n: number, symbol: string) => {
  const dp = symbol.includes('JPY') ? 3 : 5
  return n.toFixed(dp)
}

function Loading() {
  return (
    <div className="flex items-center justify-center h-64">
      <div className="text-slate-500 pulse-subtle text-lg">Connecting to engine...</div>
    </div>
  )
}

export function MarketData({ data }: { data: EngineData | null }) {
  const [expanded, setExpanded] = useState<string | null>(null)

  if (!data) return <Loading />

  const symbols = Object.keys(data.book)

  return (
    <div className="space-y-4">
      <div className="bg-[#111827] border border-[#1e293b] rounded-xl overflow-hidden">
        <table className="w-full text-sm">
          <thead>
            <tr className="text-slate-500 border-b border-[#1e293b] bg-[#0d1421]">
              <th className="text-left py-3 px-5 font-medium"></th>
              <th className="text-left py-3 px-5 font-medium">Symbol</th>
              <th className="text-right py-3 px-5 font-medium">Best Bid</th>
              <th className="text-right py-3 px-5 font-medium">Best Ask</th>
              <th className="text-right py-3 px-5 font-medium">Spread (pips)</th>
              <th className="text-right py-3 px-5 font-medium">Mid</th>
              <th className="text-center py-3 px-5 font-medium">LPs</th>
            </tr>
          </thead>
          <tbody>
            {symbols.map((symbol) => {
              const lpQuotes = data.book[symbol]
              const lps = Object.entries(lpQuotes)
              const bestBid = Math.max(...lps.map(([, q]) => q.bid))
              const bestAsk = Math.min(...lps.map(([, q]) => q.ask))
              const pipSize = PIP_SIZE[symbol] ?? 0.0001
              const spread = (bestAsk - bestBid) / pipSize
              const mid = (bestBid + bestAsk) / 2
              const isExpanded = expanded === symbol

              return (
                <SymbolRow
                  key={symbol}
                  symbol={symbol}
                  bestBid={bestBid}
                  bestAsk={bestAsk}
                  spread={spread}
                  mid={mid}
                  lpCount={lps.length}
                  isExpanded={isExpanded}
                  onToggle={() => setExpanded(isExpanded ? null : symbol)}
                  lpQuotes={lpQuotes}
                />
              )
            })}
          </tbody>
        </table>
      </div>
    </div>
  )
}

function SymbolRow({
  symbol, bestBid, bestAsk, spread, mid, lpCount, isExpanded, onToggle, lpQuotes,
}: {
  symbol: string
  bestBid: number
  bestAsk: number
  spread: number
  mid: number
  lpCount: number
  isExpanded: boolean
  onToggle: () => void
  lpQuotes: Record<string, LpQuote>
}) {
  return (
    <>
      <tr
        className="border-b border-[#1e293b]/50 hover:bg-[#1a2235] cursor-pointer transition-colors"
        onClick={onToggle}
      >
        <td className="py-3 px-5 text-slate-500">
          <svg className={`w-4 h-4 transition-transform ${isExpanded ? 'rotate-90' : ''}`} fill="none" viewBox="0 0 24 24" stroke="currentColor">
            <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M9 5l7 7-7 7" />
          </svg>
        </td>
        <td className="py-3 px-5 font-semibold text-white">{symbol}</td>
        <td className="py-3 px-5 text-right font-mono tabular-nums text-emerald-400">{fmtPx(bestBid, symbol)}</td>
        <td className="py-3 px-5 text-right font-mono tabular-nums text-red-400">{fmtPx(bestAsk, symbol)}</td>
        <td className="py-3 px-5 text-right font-mono tabular-nums">
          <span className={spread < 2 ? 'text-emerald-400' : spread < 5 ? 'text-amber-400' : 'text-red-400'}>
            {spread.toFixed(1)}
          </span>
        </td>
        <td className="py-3 px-5 text-right font-mono tabular-nums text-slate-300">{fmtPx(mid, symbol)}</td>
        <td className="py-3 px-5 text-center">
          <span className="inline-block px-2 py-0.5 bg-blue-500/15 text-blue-400 rounded text-xs font-medium">{lpCount}</span>
        </td>
      </tr>
      {isExpanded && (
        <tr>
          <td colSpan={7} className="bg-[#0a1020] px-5 py-3">
            <table className="w-full text-xs">
              <thead>
                <tr className="text-slate-500">
                  <th className="text-left py-1.5 pr-4 font-medium">LP</th>
                  <th className="text-right py-1.5 pr-4 font-medium">Bid</th>
                  <th className="text-right py-1.5 pr-4 font-medium">Ask</th>
                  <th className="text-right py-1.5 pr-4 font-medium">Spread (pips)</th>
                  <th className="text-right py-1.5 font-medium">Age (ms)</th>
                </tr>
              </thead>
              <tbody>
                {Object.entries(lpQuotes).map(([lp, q]) => {
                  const pipSize = PIP_SIZE[symbol] ?? 0.0001
                  const lpSpread = (q.ask - q.bid) / pipSize
                  return (
                    <tr key={lp} className="border-t border-[#1e293b]/30">
                      <td className="py-1.5 pr-4 text-slate-300">{lp}</td>
                      <td className="py-1.5 pr-4 text-right font-mono tabular-nums text-slate-300">{fmtPx(q.bid, symbol)}</td>
                      <td className="py-1.5 pr-4 text-right font-mono tabular-nums text-slate-300">{fmtPx(q.ask, symbol)}</td>
                      <td className="py-1.5 pr-4 text-right font-mono tabular-nums text-slate-400">{lpSpread.toFixed(1)}</td>
                      <td className={`py-1.5 text-right font-mono tabular-nums ${q.ageMs > 1000 ? 'text-amber-400' : 'text-slate-400'}`}>
                        {q.ageMs}
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </td>
        </tr>
      )}
    </>
  )
}
