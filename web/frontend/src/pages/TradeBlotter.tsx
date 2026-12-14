import { useState } from 'react'
import type { EngineData } from '../types'

const fmtQty = (n: number) =>
  new Intl.NumberFormat('en-US', { maximumFractionDigits: 0 }).format(n)

const fmtPx = (n: number, symbol: string) => {
  const dp = symbol.includes('JPY') ? 3 : 5
  return n.toFixed(dp)
}

type Filter = 'ALL' | 'CLIENT' | 'HEDGE'

function Loading() {
  return (
    <div className="flex items-center justify-center h-64">
      <div className="text-slate-500 pulse-subtle text-lg">Connecting to engine...</div>
    </div>
  )
}

export function TradeBlotter({ data }: { data: EngineData | null }) {
  const [filter, setFilter] = useState<Filter>('ALL')
  const [search, setSearch] = useState('')

  if (!data) return <Loading />

  const clientCount = data.trades.filter((t) => t.kind === 'CLIENT').length
  const hedgeCount = data.trades.filter((t) => t.kind === 'HEDGE').length

  const filtered = data.trades.filter((t) => {
    if (filter !== 'ALL' && t.kind !== filter) return false
    if (search) {
      const q = search.toUpperCase()
      return t.counterparty.includes(q) || t.symbol.includes(q) || t.orderId.includes(q)
    }
    return true
  })

  return (
    <div className="space-y-4">
      {/* Filters */}
      <div className="flex items-center justify-between gap-4 flex-wrap">
        <div className="flex gap-2">
          {([
            ['ALL', data.trades.length],
            ['CLIENT', clientCount],
            ['HEDGE', hedgeCount],
          ] as [Filter, number][]).map(([f, count]) => (
            <button
              key={f}
              onClick={() => setFilter(f)}
              className={`px-3 py-1.5 rounded-lg text-xs font-medium transition-colors ${
                filter === f
                  ? 'bg-blue-500/20 text-blue-400 border border-blue-500/30'
                  : 'bg-[#111827] text-slate-400 border border-[#1e293b] hover:text-slate-200'
              }`}
            >
              {f} <span className="ml-1 opacity-70">{count}</span>
            </button>
          ))}
        </div>
        <div className="relative">
          <input
            type="text"
            placeholder="Search counterparty, symbol..."
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            className="bg-[#111827] border border-[#1e293b] rounded-lg px-3 py-1.5 text-xs text-slate-200 placeholder-slate-500 w-64 focus:outline-none focus:border-blue-500/50"
          />
        </div>
      </div>

      {/* Total */}
      <div className="text-xs text-slate-500">
        Showing {filtered.length} of {data.blotterSize} total trades
      </div>

      {/* Table */}
      <div className="bg-[#111827] border border-[#1e293b] rounded-xl overflow-hidden">
        <div className="overflow-x-auto max-h-[calc(100vh-280px)]">
          <table className="w-full text-xs">
            <thead className="sticky top-0 bg-[#0d1421] z-10">
              <tr className="text-slate-500 border-b border-[#1e293b]">
                <th className="text-left py-2.5 px-4 font-medium">Time</th>
                <th className="text-left py-2.5 px-4 font-medium">Type</th>
                <th className="text-left py-2.5 px-4 font-medium">Counterparty</th>
                <th className="text-left py-2.5 px-4 font-medium">Side</th>
                <th className="text-right py-2.5 px-4 font-medium">Quantity</th>
                <th className="text-left py-2.5 px-4 font-medium">Symbol</th>
                <th className="text-right py-2.5 px-4 font-medium">Price</th>
                <th className="text-left py-2.5 px-4 font-medium">Order ID</th>
              </tr>
            </thead>
            <tbody>
              {filtered.map((t) => (
                <tr key={t.orderId} className="border-b border-[#1e293b]/30 hover:bg-[#1a2235] transition-colors">
                  <td className="py-2 px-4 font-mono tabular-nums text-slate-400">{t.time.substring(11, 23)}</td>
                  <td className="py-2 px-4">
                    <span className={`inline-block px-1.5 py-0.5 rounded text-[10px] font-semibold ${
                      t.kind === 'CLIENT' ? 'bg-blue-500/20 text-blue-400' : 'bg-amber-500/20 text-amber-400'
                    }`}>
                      {t.kind}
                    </span>
                  </td>
                  <td className="py-2 px-4 text-slate-300">{t.counterparty}</td>
                  <td className={`py-2 px-4 font-semibold ${t.side === 'BUY' ? 'text-emerald-400' : 'text-red-400'}`}>
                    {t.side}
                  </td>
                  <td className="py-2 px-4 text-right font-mono tabular-nums text-slate-300">{fmtQty(t.qty)}</td>
                  <td className="py-2 px-4 text-slate-300">{t.symbol}</td>
                  <td className="py-2 px-4 text-right font-mono tabular-nums text-slate-300">{fmtPx(t.price, t.symbol)}</td>
                  <td className="py-2 px-4 font-mono text-slate-500">{t.orderId}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  )
}
