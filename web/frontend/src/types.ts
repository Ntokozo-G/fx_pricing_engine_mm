export interface Position {
  symbol: string
  qty: number
  avgPx: number
  mid: number
  realizedUsd: number
  unrealizedUsd: number
  pnlUsd: number
  grossTraded: number
}

export interface Stats {
  clientOrders: number
  clientFills: number
  clientRejects: number
  quotesSent: number
  hedgesSent: number
  hedgesFilled: number
  hedgesRejected: number
  hedgesTimedOut: number
  totalPnlUsd: number
}

export interface LpQuote {
  bid: number
  ask: number
  ageMs: number
}

export interface TradeRecord {
  time: string
  kind: 'CLIENT' | 'HEDGE'
  counterparty: string
  orderId: string
  symbol: string
  side: 'BUY' | 'SELL'
  qty: number
  price: number
}

export interface FixMessageEntry {
  id: number
  ts: number
  session: string
  dir: 'IN' | 'OUT'
  msgType: string
  msgTypeName: string
  sender: string
  target: string
  seqNum: number
  summary: string
  raw: string
}

export interface LogEntry {
  id: number
  ts: number
  level: 'DEBUG' | 'INFO' | 'WARN'
  who: string
  msg: string
}

export interface LpScore {
  fillCount: number
  rejectCount: number
  avgLatencyMs: number
  fillRate: number
}

export interface RiskSnapshot {
  circuitBreakerTripped: boolean
  grossNotional: number
  maxGrossNotional: number
  dailyPnl: number
  dailyLossLimit: number
  positionUtilisation: Record<string, number>
  clientOrderRates: Record<string, number>
}

export interface WorkingOrder {
  orderId: string
  clOrdId: string
  client: string
  symbol: string
  side: 'BUY' | 'SELL'
  qty: number
  limitPrice: number
  stopPrice: number
  type: 'LIMIT' | 'STOP' | 'STOP_LIMIT'
  status: 'NEW' | 'WORKING' | 'FILLED' | 'CANCELLED' | 'EXPIRED'
  ocoId: string | null
}

export interface EngineData {
  positions: Record<string, Position>
  stats: Stats
  book: Record<string, Record<string, LpQuote>>
  lpStatus: Record<string, boolean>
  trades: TradeRecord[]
  blotterSize: number
  fixMessages: FixMessageEntry[]
  logs: LogEntry[]
  lpScores: Record<string, LpScore>
  risk: RiskSnapshot
  volatility: Record<string, number>
  workingOrders: WorkingOrder[]
}
