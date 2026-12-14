import type { ReactNode } from 'react'

const tabs = [
  { id: 'dashboard', label: 'Dashboard' },
  { id: 'market', label: 'Market Data' },
  { id: 'trades', label: 'Trades' },
  { id: 'lps', label: 'Liquidity Providers' },
  { id: 'fix', label: 'FIX Messages' },
] as const

export type TabId = (typeof tabs)[number]['id']

interface LayoutProps {
  activeTab: TabId
  onTabChange: (tab: TabId) => void
  connected: boolean
  children: ReactNode
}

export function Layout({ activeTab, onTabChange, connected, children }: LayoutProps) {
  return (
    <div className="min-h-screen bg-[#060b14]">
      <header className="bg-[#0d1421] border-b border-[#1e293b]">
        <div className="max-w-[1600px] mx-auto px-6">
          <div className="flex items-center justify-between h-14">
            <div className="flex items-center gap-2">
              <div className="w-2 h-2 rounded-full bg-blue-500" />
              <h1 className="text-lg font-semibold text-white tracking-tight">FX Platform</h1>
            </div>
            <div className="flex items-center gap-2 text-sm">
              <div className={`w-2 h-2 rounded-full ${connected ? 'bg-emerald-400' : 'bg-red-400 pulse-subtle'}`} />
              <span className={connected ? 'text-emerald-400' : 'text-red-400'}>
                {connected ? 'Connected' : 'Disconnected'}
              </span>
            </div>
          </div>
          <nav className="flex gap-1 -mb-px">
            {tabs.map((tab) => (
              <button
                key={tab.id}
                onClick={() => onTabChange(tab.id)}
                className={`px-4 py-2.5 text-sm font-medium transition-colors border-b-2 ${
                  activeTab === tab.id
                    ? 'border-blue-500 text-white'
                    : 'border-transparent text-slate-400 hover:text-slate-200 hover:border-slate-600'
                }`}
              >
                {tab.label}
              </button>
            ))}
          </nav>
        </div>
      </header>
      <main className="max-w-[1600px] mx-auto p-6">{children}</main>
    </div>
  )
}
