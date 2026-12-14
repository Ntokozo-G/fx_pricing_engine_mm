import { useEffect, useRef } from 'react'
import type { EngineData } from '../types'

export interface PricePoint {
  t: number
  bid: number
  ask: number
  mid: number
}

export type PriceHistory = Record<string, PricePoint[]>

const MAX_POINTS = 120

export function usePriceHistory(data: EngineData | null): PriceHistory {
  const historyRef = useRef<PriceHistory>({})
  const lastTsRef = useRef<number>(0)

  useEffect(() => {
    if (!data) return
    const now = Date.now()
    if (now - lastTsRef.current < 900) return
    lastTsRef.current = now

    const { book } = data
    for (const symbol of Object.keys(book)) {
      if (!historyRef.current[symbol]) historyRef.current[symbol] = []
      const lps = Object.values(book[symbol])
      if (lps.length === 0) continue
      const bestBid = Math.max(...lps.map((q) => q.bid).filter((b) => b > 0))
      const bestAsk = Math.min(...lps.map((q) => q.ask).filter((a) => a > 0))
      if (!isFinite(bestBid) || !isFinite(bestAsk)) continue
      const arr = historyRef.current[symbol]
      arr.push({ t: now, bid: bestBid, ask: bestAsk, mid: (bestBid + bestAsk) / 2 })
      if (arr.length > MAX_POINTS) arr.splice(0, arr.length - MAX_POINTS)
    }
  }, [data])

  return historyRef.current
}
