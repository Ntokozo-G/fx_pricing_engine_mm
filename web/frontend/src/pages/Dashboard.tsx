import { useMemo } from 'react'
import {
  AreaChart, Area, XAxis, YAxis, Tooltip, ResponsiveContainer,
  BarChart, Bar, Cell, CartesianGrid, Legend,
} from 'recharts'
import type { EngineData } from '../types'
import { usePriceHistory } from '../hooks/usePriceHistory'

const fmtQty = (n: number) =>
  new Intl.NumberFormat('en-US', { maximumFractionDigits: 0 }).format(n)

const fmtZar = (n: number) =>
  new Intl.NumberFormat('en-ZA', { style: 'currency', currency: 'ZAR', minimumFractionDigits: 2 }).format(n)

const fmtPx = (n: number, symbol: string) => {
  const dp = symbol.includes('JPY') ? 3 : 5
  return n.toFixed(dp)
}

const fmtVol = (n: number) => {
  if (n >= 1_000_000_000) return `${(n / 1_000_000_000).toFixed(1)}B`
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(0)}M`
  return fmtQty(n)
}

const LP_COLORS = ['#3b82f6', '#10b981', '#f59e0b', '#ef4444', '#8b5cf6', '#ec4899']

function Loading() {
  return (
    <div className="flex items-center justify-center h-64">
      <div className="text-slate-500 pulse-subtle text-lg">Connecting to engine...</div>
    </div>
  )
}

function PriceTooltip({ active, payload, label, symbol }: any) {
  if (!active || !payload?.length) return null
  const d = payload[0]?.payload
  if (!d) return null
  const dp = symbol?.includes('JPY') ? 3 : 5
  return (
    <div className="bg-[#1e293b] border border-[#334155] rounded-lg px-3 py-2 text-xs shadow-xl">
      <div className="text-slate-400 mb-1">{new Date(d.t).toLocaleTimeString('en-GB', { hour12: false })}</div>
      <div className="flex gap-3">
        <span className="text-cyan-400">Bid {d.bid.toFixed(dp)}</span>
        <span className="text-amber-400">Ask {d.ask.toFixed(dp)}</span>
      </div>
      <div className="text-slate-300 mt-0.5">Spread {((d.ask - d.bid) * (symbol?.includes('JPY') ? 1000 : 100000)).toFixed(1)} pips</div>
    </div>
  )
}

function MiniPriceChart({ symbol, points }: { symbol: string; points: { t: number; bid: number; ask: number; mid: number }[] }) {
  if (points.length < 2) {
    return (
      <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-4 h-[200px] flex items-center justify-center">
        <div className="text-slate-600 text-xs">Collecting {symbol} data...</div>
      </div>
    )
  }

  const dp = symbol.includes('JPY') ? 3 : 5
  const latest = points[points.length - 1]
  const first = points[0]
  const change = latest.mid - first.mid
  const changePips = change * (symbol.includes('JPY') ? 1000 : 100000)

  const allValues = points.flatMap((p) => [p.bid, p.ask])
  const min = Math.min(...allValues)
  const max = Math.max(...allValues)
  const pad = (max - min) * 0.1 || 0.0001
  const domain: [number, number] = [min - pad, max + pad]

  return (
    <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-4">
      <div className="flex items-center justify-between mb-2">
        <div>
          <span className="text-sm font-semibold text-white">{symbol}</span>
          <span className="text-xs text-slate-500 ml-2">{latest.mid.toFixed(dp)}</span>
        </div>
        <span className={`text-xs font-mono tabular-nums ${changePips >= 0 ? 'text-emerald-400' : 'text-red-400'}`}>
          {changePips >= 0 ? '+' : ''}{changePips.toFixed(1)} pips
        </span>
      </div>
      <ResponsiveContainer width="100%" height={140}>
        <AreaChart data={points} margin={{ top: 4, right: 4, bottom: 0, left: 0 }}>
          <defs>
            <linearGradient id={`bidGrad-${symbol}`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#06b6d4" stopOpacity={0.3} />
              <stop offset="100%" stopColor="#06b6d4" stopOpacity={0} />
            </linearGradient>
            <linearGradient id={`askGrad-${symbol}`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#f59e0b" stopOpacity={0.15} />
              <stop offset="100%" stopColor="#f59e0b" stopOpacity={0} />
            </linearGradient>
          </defs>
          <YAxis domain={domain} hide />
          <XAxis dataKey="t" hide />
          <Tooltip content={<PriceTooltip symbol={symbol} />} />
          <Area type="monotone" dataKey="bid" stroke="#06b6d4" strokeWidth={1.5} fill={`url(#bidGrad-${symbol})`} dot={false} isAnimationActive={false} />
          <Area type="monotone" dataKey="ask" stroke="#f59e0b" strokeWidth={1.5} fill={`url(#askGrad-${symbol})`} dot={false} isAnimationActive={false} />
        </AreaChart>
      </ResponsiveContainer>
    </div>
  )
}

function LpSpreadChart({ data }: { data: EngineData }) {
  const chartData = useMemo(() => {
    const rows: { symbol: string; [lp: string]: number | string }[] = []
    const symbols = Object.keys(data.book).sort()
    for (const symbol of symbols) {
      const row: any = { symbol }
      const lpQuotes = data.book[symbol]
      for (const [lp, q] of Object.entries(lpQuotes)) {
        if (q.bid > 0 && q.ask > 0) {
          const pipMultiplier = symbol.includes('JPY') ? 1000 : 100000
          row[lp] = +((q.ask - q.bid) * pipMultiplier).toFixed(2)
        }
      }
      rows.push(row)
    }
    return rows
  }, [data.book])

  const lpNames = useMemo(() => {
    const names = new Set<string>()
    for (const sym of Object.values(data.book)) {
      for (const lp of Object.keys(sym)) names.add(lp)
    }
    return Array.from(names).sort()
  }, [data.book])

  if (chartData.length === 0) return null

  return (
    <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-4">
      <div className="flex items-center justify-between mb-2">
        <span className="text-sm font-semibold text-white">LP Spreads</span>
        <span className="text-xs text-slate-500">pips</span>
      </div>
      <ResponsiveContainer width="100%" height={200}>
        <BarChart data={chartData} margin={{ top: 4, right: 4, bottom: 0, left: 0 }} barGap={1} barCategoryGap="20%">
          <CartesianGrid strokeDasharray="3 3" stroke="#1e293b" vertical={false} />
          <XAxis dataKey="symbol" tick={{ fill: '#94a3b8', fontSize: 11 }} axisLine={false} tickLine={false} />
          <YAxis tick={{ fill: '#64748b', fontSize: 10 }} axisLine={false} tickLine={false} width={30} />
          <Tooltip
            contentStyle={{ backgroundColor: '#1e293b', border: '1px solid #334155', borderRadius: 8, fontSize: 12 }}
            labelStyle={{ color: '#e2e8f0' }}
            itemStyle={{ color: '#94a3b8' }}
            formatter={(value: number) => [`${value} pips`]}
          />
          <Legend iconType="circle" iconSize={8} wrapperStyle={{ fontSize: 11, color: '#94a3b8' }} />
          {lpNames.map((lp, i) => (
            <Bar key={lp} dataKey={lp} fill={LP_COLORS[i % LP_COLORS.length]} radius={[3, 3, 0, 0]} maxBarSize={28} />
          ))}
        </BarChart>
      </ResponsiveContainer>
    </div>
  )
}

function LpStatusCards({ data }: { data: EngineData }) {
  const lpNames = Object.keys(data.lpStatus).sort()
  const quoteAges = useMemo(() => {
    const ages: Record<string, number[]> = {}
    for (const sym of Object.values(data.book)) {
      for (const [lp, q] of Object.entries(sym)) {
        if (!ages[lp]) ages[lp] = []
        ages[lp].push(q.ageMs)
      }
    }
    return ages
  }, [data.book])

  return (
    <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-4">
      <span className="text-sm font-semibold text-white">LP Status</span>
      <div className="mt-3 grid grid-cols-1 gap-2">
        {lpNames.map((lp, i) => {
          const connected = data.lpStatus[lp]
          const ages = quoteAges[lp] || []
          const avgAge = ages.length > 0 ? Math.round(ages.reduce((a, b) => a + b, 0) / ages.length) : 0
          return (
            <div key={lp} className="flex items-center justify-between py-1.5 px-2 rounded-lg hover:bg-[#1a2235]">
              <div className="flex items-center gap-2">
                <div className="w-2 h-2 rounded-full" style={{ backgroundColor: LP_COLORS[i % LP_COLORS.length] }} />
                <span className="text-xs font-medium text-slate-300">{lp}</span>
              </div>
              <div className="flex items-center gap-3">
                <span className="text-[10px] text-slate-500 font-mono">{avgAge}ms avg</span>
                <span className={`text-[10px] font-semibold ${connected ? 'text-emerald-400' : 'text-red-400'}`}>
                  {connected ? 'LIVE' : 'DOWN'}
                </span>
              </div>
            </div>
          )
        })}
      </div>
    </div>
  )
}

export function Dashboard({ data }: { data: EngineData | null }) {
  const priceHistory = usePriceHistory(data)

  const usdZarRate = useMemo(() => {
    if (!data) return 18
    const zarQuotes = data.book['USD/ZAR']
    if (!zarQuotes) return 18
    const lps = Object.values(zarQuotes)
    const bids = lps.map((q) => q.bid).filter((b) => b > 0)
    const asks = lps.map((q) => q.ask).filter((a) => a > 0)
    if (bids.length === 0 || asks.length === 0) return 18
    return (Math.max(...bids) + Math.min(...asks)) / 2
  }, [data?.book])

  if (!data) return <Loading />

  const { positions, stats, trades } = data
  const posEntries = Object.values(positions)
  const symbols = Object.keys(data.book).sort()
  const toZar = (usd: number) => usd * usdZarRate
  const pnl = toZar(stats.totalPnlUsd)

  return (
    <div className="space-y-5">
      {/* P&L Header */}
      <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-6">
        <div className="flex items-center justify-between">
          <div>
            <div className="text-sm text-slate-400 mb-1">Total P&L</div>
            <div className={`text-4xl font-bold font-mono tabular-nums ${pnl >= 0 ? 'text-emerald-400' : 'text-red-400'}`}>
              {fmtZar(pnl)}
            </div>
          </div>
          <div className="flex gap-8 text-right">
            <div>
              <div className="text-xs text-slate-500 uppercase tracking-wider">Quotes Sent</div>
              <div className="text-xl font-mono tabular-nums text-slate-200">{fmtQty(stats.quotesSent)}</div>
            </div>
            <div>
              <div className="text-xs text-slate-500 uppercase tracking-wider">Total Trades</div>
              <div className="text-xl font-mono tabular-nums text-slate-200">{fmtQty(data.blotterSize)}</div>
            </div>
          </div>
        </div>
      </div>

      {/* Position Cards */}
      <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-4 gap-4">
        {posEntries.map((p) => {
          const pnlVal = toZar(p.pnlUsd)
          return (
            <div key={p.symbol} className="bg-[#111827] border border-[#1e293b] rounded-xl p-5">
              <div className="flex items-center justify-between mb-3">
                <span className="text-sm font-semibold text-white">{p.symbol}</span>
                <span className={`text-sm font-mono tabular-nums font-semibold ${pnlVal >= 0 ? 'text-emerald-400' : 'text-red-400'}`}>
                  {fmtZar(pnlVal)}
                </span>
              </div>
              <div className="grid grid-cols-2 gap-y-2.5 text-xs">
                <div>
                  <div className="text-slate-500">Position</div>
                  <div className={`font-mono tabular-nums ${p.qty > 0 ? 'text-emerald-300' : p.qty < 0 ? 'text-red-300' : 'text-slate-300'}`}>
                    {fmtQty(p.qty)}
                  </div>
                </div>
                <div>
                  <div className="text-slate-500">Volume</div>
                  <div className="font-mono tabular-nums text-slate-300">{fmtVol(p.grossTraded)}</div>
                </div>
                <div>
                  <div className="text-slate-500">Avg Price</div>
                  <div className="font-mono tabular-nums text-slate-300">{fmtPx(p.avgPx, p.symbol)}</div>
                </div>
                <div>
                  <div className="text-slate-500">Mid</div>
                  <div className="font-mono tabular-nums text-slate-300">{fmtPx(p.mid, p.symbol)}</div>
                </div>
              </div>
            </div>
          )
        })}
      </div>

      {/* Market Data Charts + LP Panel */}
      <div className="grid grid-cols-1 xl:grid-cols-3 gap-4">
        <div className="xl:col-span-2 grid grid-cols-1 md:grid-cols-2 gap-4">
          {symbols.map((symbol) => (
            <MiniPriceChart key={symbol} symbol={symbol} points={priceHistory[symbol] || []} />
          ))}
        </div>
        <div className="space-y-4">
          <LpSpreadChart data={data} />
          <LpStatusCards data={data} />
        </div>
      </div>

      {/* Stats Row */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        {/* Client Orders */}
        <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-5">
          <div className="text-sm font-semibold text-white mb-3">Client Orders</div>
          <div className="flex items-end gap-6 mb-3">
            <div>
              <div className="text-xs text-slate-500">Received</div>
              <div className="text-2xl font-mono tabular-nums text-slate-200">{fmtQty(stats.clientOrders)}</div>
            </div>
            <div>
              <div className="text-xs text-emerald-500">Filled</div>
              <div className="text-lg font-mono tabular-nums text-emerald-400">{fmtQty(stats.clientFills)}</div>
            </div>
            <div>
              <div className="text-xs text-red-500">Rejected</div>
              <div className="text-lg font-mono tabular-nums text-red-400">{fmtQty(stats.clientRejects)}</div>
            </div>
          </div>
          {stats.clientOrders > 0 && (
            <div className="w-full bg-[#1e293b] rounded-full h-2">
              <div
                className="bg-emerald-500 h-2 rounded-full transition-all duration-500"
                style={{ width: `${(stats.clientFills / stats.clientOrders) * 100}%` }}
              />
            </div>
          )}
          <div className="text-xs text-slate-500 mt-1">
            {stats.clientOrders > 0 ? `${((stats.clientFills / stats.clientOrders) * 100).toFixed(1)}% fill rate` : ''}
          </div>
        </div>

        {/* Hedge Orders */}
        <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-5">
          <div className="text-sm font-semibold text-white mb-3">Hedge Orders</div>
          <div className="flex items-end gap-6 mb-3">
            <div>
              <div className="text-xs text-slate-500">Sent</div>
              <div className="text-2xl font-mono tabular-nums text-slate-200">{fmtQty(stats.hedgesSent)}</div>
            </div>
            <div>
              <div className="text-xs text-emerald-500">Filled</div>
              <div className="text-lg font-mono tabular-nums text-emerald-400">{fmtQty(stats.hedgesFilled)}</div>
            </div>
            <div>
              <div className="text-xs text-amber-500">Rejected</div>
              <div className="text-lg font-mono tabular-nums text-amber-400">{fmtQty(stats.hedgesRejected)}</div>
            </div>
            <div>
              <div className="text-xs text-red-500">Timed Out</div>
              <div className="text-lg font-mono tabular-nums text-red-400">{fmtQty(stats.hedgesTimedOut)}</div>
            </div>
          </div>
          {stats.hedgesSent > 0 && (
            <div className="w-full bg-[#1e293b] rounded-full h-2">
              <div
                className="bg-emerald-500 h-2 rounded-full transition-all duration-500"
                style={{ width: `${(stats.hedgesFilled / stats.hedgesSent) * 100}%` }}
              />
            </div>
          )}
          <div className="text-xs text-slate-500 mt-1">
            {stats.hedgesSent > 0 ? `${((stats.hedgesFilled / stats.hedgesSent) * 100).toFixed(1)}% fill rate` : ''}
          </div>
        </div>
      </div>

      {/* Risk Controls & LP Scorecards */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        {/* Risk Controls */}
        <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-5">
          <div className="flex items-center justify-between mb-4">
            <span className="text-sm font-semibold text-white">Risk Controls</span>
            {data.risk?.circuitBreakerTripped && (
              <span className="text-[10px] font-semibold bg-red-500/20 text-red-400 px-2 py-0.5 rounded">
                CIRCUIT BREAKER TRIPPED
              </span>
            )}
          </div>
          {data.risk && (
            <div className="space-y-4">
              <div>
                <div className="flex items-center justify-between text-xs mb-1">
                  <span className="text-slate-400">Daily P&L</span>
                  <span className={`font-mono tabular-nums ${data.risk.dailyPnl >= 0 ? 'text-emerald-400' : 'text-red-400'}`}>
                    {fmtZar(toZar(data.risk.dailyPnl))} / {fmtZar(toZar(data.risk.dailyLossLimit))}
                  </span>
                </div>
                <div className="w-full bg-[#1e293b] rounded-full h-2">
                  <div
                    className={`h-2 rounded-full transition-all duration-500 ${
                      data.risk.dailyLossLimit !== 0 && Math.abs(data.risk.dailyPnl / data.risk.dailyLossLimit) > 0.8
                        ? 'bg-red-500' : 'bg-emerald-500'
                    }`}
                    style={{ width: `${Math.min(100, data.risk.dailyLossLimit !== 0
                      ? Math.abs(data.risk.dailyPnl / data.risk.dailyLossLimit) * 100 : 0)}%` }}
                  />
                </div>
              </div>
              <div>
                <div className="flex items-center justify-between text-xs mb-1">
                  <span className="text-slate-400">Gross Notional</span>
                  <span className="font-mono tabular-nums text-slate-300">
                    {fmtVol(data.risk.grossNotional)} / {fmtVol(data.risk.maxGrossNotional)}
                  </span>
                </div>
                <div className="w-full bg-[#1e293b] rounded-full h-2">
                  <div
                    className={`h-2 rounded-full transition-all duration-500 ${
                      data.risk.maxGrossNotional > 0 && data.risk.grossNotional / data.risk.maxGrossNotional > 0.8
                        ? 'bg-amber-500' : 'bg-blue-500'
                    }`}
                    style={{ width: `${Math.min(100, data.risk.maxGrossNotional > 0
                      ? (data.risk.grossNotional / data.risk.maxGrossNotional) * 100 : 0)}%` }}
                  />
                </div>
              </div>
              {Object.keys(data.risk.positionUtilisation).length > 0 && (
                <div>
                  <div className="text-xs text-slate-400 mb-2">Position Utilisation</div>
                  <div className="space-y-1.5">
                    {Object.entries(data.risk.positionUtilisation).map(([sym, util]) => (
                      <div key={sym} className="flex items-center gap-2">
                        <span className="text-[10px] text-slate-500 w-16 shrink-0">{sym}</span>
                        <div className="flex-1 bg-[#1e293b] rounded-full h-1.5">
                          <div
                            className={`h-1.5 rounded-full ${Math.abs(util) > 80 ? 'bg-red-500' : Math.abs(util) > 50 ? 'bg-amber-500' : 'bg-blue-500'}`}
                            style={{ width: `${Math.min(100, Math.abs(util))}%` }}
                          />
                        </div>
                        <span className="text-[10px] font-mono tabular-nums text-slate-500 w-10 text-right">
                          {Math.abs(util).toFixed(0)}%
                        </span>
                      </div>
                    ))}
                  </div>
                </div>
              )}
              {Object.keys(data.risk.clientOrderRates).length > 0 && (
                <div>
                  <div className="text-xs text-slate-400 mb-2">Client Order Rates (per min)</div>
                  <div className="flex flex-wrap gap-2">
                    {Object.entries(data.risk.clientOrderRates).map(([client, rate]) => (
                      <div key={client} className="flex items-center gap-1.5 bg-[#1e293b] rounded-lg px-2 py-1">
                        <span className="text-[10px] text-slate-400">{client}</span>
                        <span className={`text-[10px] font-mono tabular-nums font-semibold ${
                          rate > 50 ? 'text-amber-400' : 'text-slate-300'
                        }`}>{rate}</span>
                      </div>
                    ))}
                  </div>
                </div>
              )}
            </div>
          )}
        </div>

        {/* LP Scorecards */}
        <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-5">
          <div className="text-sm font-semibold text-white mb-4">LP Scorecards</div>
          {data.lpScores && Object.keys(data.lpScores).length > 0 ? (
            <div className="space-y-3">
              {Object.entries(data.lpScores).sort(([,a], [,b]) => b.fillRate - a.fillRate).map(([lp, score], i) => (
                <div key={lp} className="bg-[#0d1117] border border-[#1e293b] rounded-lg p-3">
                  <div className="flex items-center justify-between mb-2">
                    <div className="flex items-center gap-2">
                      <div className="w-2 h-2 rounded-full" style={{ backgroundColor: LP_COLORS[i % LP_COLORS.length] }} />
                      <span className="text-xs font-semibold text-white">{lp}</span>
                    </div>
                    <span className={`text-xs font-mono tabular-nums font-semibold ${
                      score.fillRate >= 0.9 ? 'text-emerald-400' : score.fillRate >= 0.5 ? 'text-amber-400' : 'text-red-400'
                    }`}>
                      {(score.fillRate * 100).toFixed(1)}% fill
                    </span>
                  </div>
                  <div className="grid grid-cols-3 gap-3 text-center">
                    <div>
                      <div className="text-[10px] text-slate-500">Fills</div>
                      <div className="text-sm font-mono tabular-nums text-emerald-400">{fmtQty(score.fillCount)}</div>
                    </div>
                    <div>
                      <div className="text-[10px] text-slate-500">Rejects</div>
                      <div className="text-sm font-mono tabular-nums text-red-400">{fmtQty(score.rejectCount)}</div>
                    </div>
                    <div>
                      <div className="text-[10px] text-slate-500">Avg Latency</div>
                      <div className={`text-sm font-mono tabular-nums ${
                        score.avgLatencyMs < 50 ? 'text-emerald-400' : score.avgLatencyMs < 200 ? 'text-amber-400' : 'text-red-400'
                      }`}>
                        {score.avgLatencyMs.toFixed(0)}ms
                      </div>
                    </div>
                  </div>
                  <div className="mt-2 w-full bg-[#1e293b] rounded-full h-1.5">
                    <div
                      className={`h-1.5 rounded-full ${
                        score.fillRate >= 0.9 ? 'bg-emerald-500' : score.fillRate >= 0.5 ? 'bg-amber-500' : 'bg-red-500'
                      }`}
                      style={{ width: `${score.fillRate * 100}%` }}
                    />
                  </div>
                </div>
              ))}
            </div>
          ) : (
            <div className="text-xs text-slate-500">No LP activity yet</div>
          )}
        </div>
      </div>

      {/* Working Orders */}
      {data.workingOrders && data.workingOrders.length > 0 && (
        <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-5">
          <div className="flex items-center justify-between mb-3">
            <div className="flex items-center gap-2">
              <span className="text-sm font-semibold text-white">Working Orders</span>
              <span className="text-[10px] font-mono bg-[#1e293b] text-slate-400 px-1.5 py-0.5 rounded">
                {data.workingOrders.length}
              </span>
            </div>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-xs">
              <thead>
                <tr className="text-slate-500 border-b border-[#1e293b]">
                  <th className="text-left py-2 pr-3 font-medium">Order ID</th>
                  <th className="text-left py-2 pr-3 font-medium">Client</th>
                  <th className="text-left py-2 pr-3 font-medium">Symbol</th>
                  <th className="text-left py-2 pr-3 font-medium">Type</th>
                  <th className="text-left py-2 pr-3 font-medium">Side</th>
                  <th className="text-right py-2 pr-3 font-medium">Qty</th>
                  <th className="text-right py-2 pr-3 font-medium">Limit Px</th>
                  <th className="text-right py-2 pr-3 font-medium">Stop Px</th>
                  <th className="text-left py-2 pr-3 font-medium">OCO</th>
                  <th className="text-left py-2 font-medium">Status</th>
                </tr>
              </thead>
              <tbody>
                {data.workingOrders.map((o) => (
                  <tr key={o.orderId} className="border-b border-[#1e293b]/50 hover:bg-[#1a2235]">
                    <td className="py-1.5 pr-3 font-mono tabular-nums text-slate-400">{o.orderId}</td>
                    <td className="py-1.5 pr-3 text-slate-300">{o.client}</td>
                    <td className="py-1.5 pr-3 text-slate-300">{o.symbol}</td>
                    <td className="py-1.5 pr-3">
                      <span className={`inline-block px-1.5 py-0.5 rounded text-[10px] font-semibold ${
                        o.type === 'LIMIT' ? 'bg-blue-500/20 text-blue-400'
                          : o.type === 'STOP' ? 'bg-amber-500/20 text-amber-400'
                          : 'bg-purple-500/20 text-purple-400'
                      }`}>
                        {o.type.replace('_', '-')}
                      </span>
                    </td>
                    <td className={`py-1.5 pr-3 font-semibold ${o.side === 'BUY' ? 'text-emerald-400' : 'text-red-400'}`}>
                      {o.side}
                    </td>
                    <td className="py-1.5 pr-3 text-right font-mono tabular-nums text-slate-300">{fmtQty(o.qty)}</td>
                    <td className="py-1.5 pr-3 text-right font-mono tabular-nums text-slate-300">
                      {o.limitPrice > 0 ? fmtPx(o.limitPrice, o.symbol) : '-'}
                    </td>
                    <td className="py-1.5 pr-3 text-right font-mono tabular-nums text-slate-300">
                      {o.stopPrice > 0 ? fmtPx(o.stopPrice, o.symbol) : '-'}
                    </td>
                    <td className="py-1.5 pr-3 font-mono text-slate-500 text-[10px]">
                      {o.ocoId || '-'}
                    </td>
                    <td className="py-1.5">
                      <span className="inline-block px-1.5 py-0.5 rounded text-[10px] font-semibold bg-cyan-500/20 text-cyan-400">
                        {o.status}
                      </span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {/* Recent Trades */}
      <div className="bg-[#111827] border border-[#1e293b] rounded-xl p-5">
        <div className="text-sm font-semibold text-white mb-3">Recent Trades</div>
        <div className="overflow-x-auto">
          <table className="w-full text-xs">
            <thead>
              <tr className="text-slate-500 border-b border-[#1e293b]">
                <th className="text-left py-2 pr-3 font-medium">Time</th>
                <th className="text-left py-2 pr-3 font-medium">Type</th>
                <th className="text-left py-2 pr-3 font-medium">Counterparty</th>
                <th className="text-left py-2 pr-3 font-medium">Side</th>
                <th className="text-right py-2 pr-3 font-medium">Quantity</th>
                <th className="text-left py-2 pr-3 font-medium">Symbol</th>
                <th className="text-right py-2 font-medium">Price</th>
              </tr>
            </thead>
            <tbody>
              {trades.slice(0, 15).map((t) => (
                <tr key={t.orderId} className="border-b border-[#1e293b]/50 hover:bg-[#1a2235]">
                  <td className="py-1.5 pr-3 font-mono tabular-nums text-slate-400">
                    {t.time.substring(11, 23)}
                  </td>
                  <td className="py-1.5 pr-3">
                    <span className={`inline-block px-1.5 py-0.5 rounded text-[10px] font-semibold ${
                      t.kind === 'CLIENT' ? 'bg-blue-500/20 text-blue-400' : 'bg-amber-500/20 text-amber-400'
                    }`}>
                      {t.kind}
                    </span>
                  </td>
                  <td className="py-1.5 pr-3 text-slate-300">{t.counterparty}</td>
                  <td className={`py-1.5 pr-3 font-semibold ${t.side === 'BUY' ? 'text-emerald-400' : 'text-red-400'}`}>
                    {t.side}
                  </td>
                  <td className="py-1.5 pr-3 text-right font-mono tabular-nums text-slate-300">{fmtQty(t.qty)}</td>
                  <td className="py-1.5 pr-3 text-slate-300">{t.symbol}</td>
                  <td className="py-1.5 text-right font-mono tabular-nums text-slate-300">{fmtPx(t.price, t.symbol)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  )
}
