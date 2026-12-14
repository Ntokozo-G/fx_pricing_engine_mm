import { useState } from 'react'
import { Layout, type TabId } from './components/Layout'
import { useEngine } from './hooks/useEngine'
import { Dashboard } from './pages/Dashboard'
import { MarketData } from './pages/MarketData'
import { TradeBlotter } from './pages/TradeBlotter'
import { LiquidityProviders } from './pages/LiquidityProviders'
import { FixMessages } from './pages/FixMessages'

export default function App() {
  const { data, connected } = useEngine()
  const [tab, setTab] = useState<TabId>('dashboard')

  return (
    <Layout activeTab={tab} onTabChange={setTab} connected={connected}>
      {tab === 'dashboard' && <Dashboard data={data} />}
      {tab === 'market' && <MarketData data={data} />}
      {tab === 'trades' && <TradeBlotter data={data} />}
      {tab === 'lps' && <LiquidityProviders data={data} />}
      {tab === 'fix' && <FixMessages data={data} />}
    </Layout>
  )
}
