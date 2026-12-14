import type { EngineData } from '../types'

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

export function LiquidityProviders({ data }: { data: EngineData | null }) {
  if (!data) return <Loading />

  const { lpStatus, book } = data
  const lpNames = Object.keys(lpStatus)
  const connectedCount = Object.values(lpStatus).filter(Boolean).length

  return (
    <div className="space-y-5">
      <div className="grid grid-cols-1 lg:grid-cols-3 gap-4">
        {lpNames.map((lp) => {
          const connected = lpStatus[lp]
          const quotes: { symbol: string; bid: number; ask: number; spread: number; ageMs: number }[] = []
          for (const [symbol, lps] of Object.entries(book)) {
            if (lps[lp]) {
              const q = lps[lp]
              const pipSize = PIP_SIZE[symbol] ?? 0.0001
              quotes.push({ symbol, bid: q.bid, ask: q.ask, spread: (q.ask - q.bid) / pipSize, ageMs: q.ageMs })
            }
          }

          return (
            <div key={lp} className="bg-[#111827] border border-[#1e293b] rounded-xl overflow-hidden">
              {/* Header */}
              <div className="flex items-center justify-between px-5 py-4 border-b border-[#1e293b]">
                <span className="font-semibold text-white text-sm">{lp}</span>
                <div className="flex items-center gap-2">
                  <div className={`w-2 h-2 rounded-full ${connected ? 'bg-emerald-400' : 'bg-red-400'}`} />
                  <span className={`text-xs ${connected ? 'text-emerald-400' : 'text-red-400'}`}>
                    {connected ? 'Connected' : 'Disconnected'}
                  </span>
                </div>
              </div>

              {/* Quotes */}
              {quotes.length > 0 ? (
                <table className="w-full text-xs">
                  <thead>
                    <tr className="text-slate-500 border-b border-[#1e293b]">
                      <th className="text-left py-2 px-4 font-medium">Symbol</th>
                      <th className="text-right py-2 px-4 font-medium">Bid</th>
                      <th className="text-right py-2 px-4 font-medium">Ask</th>
                      <th className="text-right py-2 px-4 font-medium">Spread</th>
                      <th className="text-right py-2 px-4 font-medium">Age</th>
                    </tr>
                  </thead>
                  <tbody>
                    {quotes.map((q) => (
                      <tr key={q.symbol} className="border-b border-[#1e293b]/30">
                        <td className="py-1.5 px-4 text-slate-300">{q.symbol}</td>
                        <td className="py-1.5 px-4 text-right font-mono tabular-nums text-emerald-400">{fmtPx(q.bid, q.symbol)}</td>
                        <td className="py-1.5 px-4 text-right font-mono tabular-nums text-red-400">{fmtPx(q.ask, q.symbol)}</td>
                        <td className="py-1.5 px-4 text-right font-mono tabular-nums text-slate-400">{q.spread.toFixed(1)}</td>
                        <td className={`py-1.5 px-4 text-right font-mono tabular-nums ${q.ageMs > 1000 ? 'text-amber-400' : 'text-slate-400'}`}>
                          {q.ageMs}ms
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              ) : (
                <div className="p-4 text-xs text-slate-500">No quotes available</div>
              )}
            </div>
          )
        })}
      </div>

      {/* Summary */}
      <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-5">
        <div className="flex items-center gap-4">
          <div className="text-sm text-slate-400">
            <span className="font-mono tabular-nums text-white">{connectedCount}</span> of{' '}
            <span className="font-mono tabular-nums text-white">{lpNames.length}</span> LPs connected
          </div>
          <div className="flex gap-1">
            {lpNames.map((lp) => (
              <div
                key={lp}
                className={`w-3 h-3 rounded-sm ${lpStatus[lp] ? 'bg-emerald-500' : 'bg-red-500'}`}
                title={lp}
              />
            ))}
          </div>
        </div>
      </div>
    </div>
  )
}
