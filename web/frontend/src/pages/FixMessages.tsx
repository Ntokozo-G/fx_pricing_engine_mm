import { useMemo, useState } from 'react'
import type { EngineData, FixMessageEntry } from '../types'

type SubTab = 'fix' | 'logs'
type DirFilter = 'ALL' | 'IN' | 'OUT'

const MSG_TYPE_COLORS: Record<string, string> = {
  A: 'bg-emerald-500/20 text-emerald-400',
  '5': 'bg-red-500/20 text-red-400',
  '0': 'bg-slate-500/20 text-slate-500',
  '1': 'bg-slate-500/20 text-slate-500',
  W: 'bg-blue-500/20 text-blue-400',
  V: 'bg-blue-500/20 text-blue-300',
  D: 'bg-amber-500/20 text-amber-400',
  '8': 'bg-purple-500/20 text-purple-400',
}

function formatTs(ts: number) {
  const d = new Date(ts)
  return d.toLocaleTimeString('en-GB', { hour12: false }) + '.' + String(d.getMilliseconds()).padStart(3, '0')
}

function parseFixFields(raw: string): { tag: string; value: string }[] {
  return raw
    .split('|')
    .filter((s) => s.includes('='))
    .map((s) => {
      const eq = s.indexOf('=')
      return { tag: s.substring(0, eq), value: s.substring(eq + 1) }
    })
}

const TAG_NAMES: Record<string, string> = {
  '8': 'BeginString', '9': 'BodyLength', '35': 'MsgType', '49': 'SenderCompID',
  '56': 'TargetCompID', '34': 'MsgSeqNum', '52': 'SendingTime', '55': 'Symbol',
  '54': 'Side', '38': 'OrderQty', '44': 'Price', '40': 'OrdType', '59': 'TimeInForce',
  '60': 'TransactTime', '11': 'ClOrdID', '37': 'OrderID', '17': 'ExecID',
  '150': 'ExecType', '39': 'OrdStatus', '32': 'LastQty', '31': 'LastPx',
  '14': 'CumQty', '151': 'LeavesQty', '6': 'AvgPx', '58': 'Text',
  '262': 'MDReqID', '263': 'SubReqType', '264': 'MarketDepth',
  '267': 'NoMDEntryTypes', '268': 'NoMDEntries', '269': 'MDEntryType',
  '270': 'MDEntryPx', '271': 'MDEntrySize', '278': 'MDEntryID',
  '146': 'NoRelatedSym', '98': 'EncryptMethod', '108': 'HeartBtInt',
  '10': 'CheckSum', '141': 'ResetSeqNumFlag', '43': 'PossDupFlag',
  '122': 'OrigSendingTime', '7': 'BeginSeqNo', '16': 'EndSeqNo',
  '36': 'NewSeqNo', '123': 'GapFillFlag', '112': 'TestReqID',
  '281': 'MDReqRejReason', '103': 'OrdRejReason',
}

function FixMessageRow({ msg }: { msg: FixMessageEntry }) {
  const [expanded, setExpanded] = useState(false)
  const colorClass = MSG_TYPE_COLORS[msg.msgType] || 'bg-slate-500/20 text-slate-400'

  return (
    <>
      <tr
        className="border-b border-[#1e293b]/50 hover:bg-[#1a2235] cursor-pointer"
        onClick={() => setExpanded(!expanded)}
      >
        <td className="py-1.5 pr-3 font-mono tabular-nums text-slate-500 text-[11px]">
          {formatTs(msg.ts)}
        </td>
        <td className="py-1.5 pr-3">
          <span className={`inline-block w-8 text-center text-[10px] font-bold rounded ${
            msg.dir === 'IN' ? 'bg-cyan-500/20 text-cyan-400' : 'bg-green-500/20 text-green-400'
          }`}>
            {msg.dir}
          </span>
        </td>
        <td className="py-1.5 pr-3">
          <span className={`inline-block px-1.5 py-0.5 rounded text-[10px] font-semibold ${colorClass}`}>
            {msg.msgTypeName}
          </span>
        </td>
        <td className="py-1.5 pr-3 text-slate-400 text-xs">
          <span className="text-slate-300">{msg.sender}</span>
          <span className="text-slate-600 mx-1">&rarr;</span>
          <span className="text-slate-300">{msg.target}</span>
        </td>
        <td className="py-1.5 pr-3 font-mono tabular-nums text-slate-500 text-xs text-right">
          {msg.seqNum}
        </td>
        <td className="py-1.5 text-slate-400 text-xs truncate max-w-[300px]">
          {msg.summary}
        </td>
        <td className="py-1.5 pl-2 text-slate-600 text-xs">
          {expanded ? '▾' : '▸'}
        </td>
      </tr>
      {expanded && (
        <tr className="border-b border-[#1e293b]/50">
          <td colSpan={7} className="p-0">
            <div className="bg-[#0a1020] p-3 mx-4 my-2 rounded-lg border border-[#1e293b]">
              <div className="font-mono text-[11px] leading-relaxed">
                {parseFixFields(msg.raw).map((f, i) => (
                  <span key={i} className="inline-block mr-3 mb-1">
                    <span className="text-slate-500">{TAG_NAMES[f.tag] || f.tag}</span>
                    <span className="text-slate-600">=</span>
                    <span className="text-slate-200">{f.value}</span>
                  </span>
                ))}
              </div>
            </div>
          </td>
        </tr>
      )}
    </>
  )
}

function Loading() {
  return (
    <div className="flex items-center justify-center h-64">
      <div className="text-slate-500 pulse-subtle text-lg">Connecting to engine...</div>
    </div>
  )
}

export function FixMessages({ data }: { data: EngineData | null }) {
  const [subTab, setSubTab] = useState<SubTab>('fix')
  const [dirFilter, setDirFilter] = useState<DirFilter>('ALL')
  const [typeFilter, setTypeFilter] = useState<string>('ALL')
  const [search, setSearch] = useState('')
  const [logLevelFilter, setLogLevelFilter] = useState<string>('ALL')

  const fixMessages = data?.fixMessages ?? []
  const logs = data?.logs ?? []

  const msgTypes = useMemo(() => {
    const types = new Set(fixMessages.map((m) => m.msgTypeName))
    return Array.from(types).sort()
  }, [fixMessages])

  const filteredFix = useMemo(() => {
    return fixMessages.filter((m) => {
      if (dirFilter !== 'ALL' && m.dir !== dirFilter) return false
      if (typeFilter !== 'ALL' && m.msgTypeName !== typeFilter) return false
      if (search && !m.raw.toLowerCase().includes(search.toLowerCase()) &&
          !m.summary.toLowerCase().includes(search.toLowerCase()) &&
          !m.session.toLowerCase().includes(search.toLowerCase())) return false
      return true
    })
  }, [fixMessages, dirFilter, typeFilter, search])

  const filteredLogs = useMemo(() => {
    return logs.filter((l) => {
      if (logLevelFilter !== 'ALL' && l.level !== logLevelFilter) return false
      if (search && !l.msg.toLowerCase().includes(search.toLowerCase()) &&
          !l.who.toLowerCase().includes(search.toLowerCase())) return false
      return true
    })
  }, [logs, logLevelFilter, search])

  if (!data) return <Loading />

  const logLevelColor = (level: string) => {
    switch (level) {
      case 'WARN': return 'text-amber-400'
      case 'DEBUG': return 'text-slate-500'
      default: return 'text-slate-300'
    }
  }

  return (
    <div className="space-y-4">
      {/* Sub-tab toggle + filters */}
      <div className="flex items-center justify-between flex-wrap gap-3">
        <div className="flex gap-1 bg-[#111827] rounded-lg p-1 border border-[#1e293b]">
          <button
            onClick={() => setSubTab('fix')}
            className={`px-4 py-1.5 text-sm font-medium rounded-md transition-colors ${
              subTab === 'fix' ? 'bg-blue-600 text-white' : 'text-slate-400 hover:text-white'
            }`}
          >
            FIX Protocol
            <span className="ml-1.5 text-xs opacity-70">{fixMessages.length}</span>
          </button>
          <button
            onClick={() => setSubTab('logs')}
            className={`px-4 py-1.5 text-sm font-medium rounded-md transition-colors ${
              subTab === 'logs' ? 'bg-blue-600 text-white' : 'text-slate-400 hover:text-white'
            }`}
          >
            Engine Logs
            <span className="ml-1.5 text-xs opacity-70">{logs.length}</span>
          </button>
        </div>

        <div className="flex items-center gap-2">
          {subTab === 'fix' && (
            <>
              {/* Direction filter */}
              <div className="flex gap-0.5 bg-[#111827] rounded-md border border-[#1e293b]">
                {(['ALL', 'IN', 'OUT'] as DirFilter[]).map((d) => (
                  <button
                    key={d}
                    onClick={() => setDirFilter(d)}
                    className={`px-2.5 py-1 text-xs font-medium transition-colors ${
                      dirFilter === d ? 'bg-[#1e293b] text-white' : 'text-slate-500 hover:text-slate-300'
                    }`}
                  >
                    {d}
                  </button>
                ))}
              </div>
              {/* MsgType filter */}
              <select
                value={typeFilter}
                onChange={(e) => setTypeFilter(e.target.value)}
                className="bg-[#111827] border border-[#1e293b] text-slate-300 text-xs rounded-md px-2 py-1 focus:outline-none focus:border-blue-500"
              >
                <option value="ALL">All Types</option>
                {msgTypes.map((t) => (
                  <option key={t} value={t}>{t}</option>
                ))}
              </select>
            </>
          )}
          {subTab === 'logs' && (
            <div className="flex gap-0.5 bg-[#111827] rounded-md border border-[#1e293b]">
              {['ALL', 'INFO', 'WARN'].map((l) => (
                <button
                  key={l}
                  onClick={() => setLogLevelFilter(l)}
                  className={`px-2.5 py-1 text-xs font-medium transition-colors ${
                    logLevelFilter === l ? 'bg-[#1e293b] text-white' : 'text-slate-500 hover:text-slate-300'
                  }`}
                >
                  {l}
                </button>
              ))}
            </div>
          )}
          {/* Search */}
          <input
            type="text"
            placeholder="Search..."
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            className="bg-[#111827] border border-[#1e293b] text-slate-300 text-xs rounded-md px-3 py-1 w-48 focus:outline-none focus:border-blue-500 placeholder-slate-600"
          />
        </div>
      </div>

      {/* FIX Protocol Messages */}
      {subTab === 'fix' && (
        <div className="bg-[#111827] border border-[#1e293b] rounded-xl overflow-hidden">
          <div className="overflow-x-auto max-h-[calc(100vh-220px)] overflow-y-auto">
            <table className="w-full text-xs">
              <thead className="sticky top-0 bg-[#111827] z-10">
                <tr className="text-slate-500 border-b border-[#1e293b]">
                  <th className="text-left py-2.5 px-3 font-medium w-28">Time</th>
                  <th className="text-left py-2.5 pr-3 font-medium w-12">Dir</th>
                  <th className="text-left py-2.5 pr-3 font-medium w-36">Type</th>
                  <th className="text-left py-2.5 pr-3 font-medium">Session</th>
                  <th className="text-right py-2.5 pr-3 font-medium w-14">Seq#</th>
                  <th className="text-left py-2.5 pr-3 font-medium">Summary</th>
                  <th className="w-6"></th>
                </tr>
              </thead>
              <tbody>
                {filteredFix.length === 0 ? (
                  <tr>
                    <td colSpan={7} className="text-center py-8 text-slate-600">
                      No messages match filters
                    </td>
                  </tr>
                ) : (
                  filteredFix.map((msg) => <FixMessageRow key={msg.id} msg={msg} />)
                )}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {/* Engine Logs */}
      {subTab === 'logs' && (
        <div className="bg-[#0a1020] border border-[#1e293b] rounded-xl overflow-hidden">
          <div className="overflow-y-auto max-h-[calc(100vh-220px)] p-1">
            {filteredLogs.length === 0 ? (
              <div className="text-center py-8 text-slate-600 text-sm">No logs match filters</div>
            ) : (
              filteredLogs.map((log) => (
                <div key={log.id} className="font-mono text-[11px] leading-6 px-3 hover:bg-[#111827]/50 flex gap-3">
                  <span className="text-slate-600 shrink-0">{formatTs(log.ts)}</span>
                  <span className={`shrink-0 w-11 ${logLevelColor(log.level)}`}>{log.level}</span>
                  <span className="text-blue-400/70 shrink-0 w-28 truncate">[{log.who}]</span>
                  <span className={logLevelColor(log.level)}>{log.msg}</span>
                </div>
              ))
            )}
          </div>
        </div>
      )}
    </div>
  )
}
