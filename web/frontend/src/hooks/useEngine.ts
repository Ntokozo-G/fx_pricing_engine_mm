import { useEffect, useRef, useState } from 'react'
import type { EngineData } from '../types'

export function useEngine() {
  const [data, setData] = useState<EngineData | null>(null)
  const [connected, setConnected] = useState(false)
  const esRef = useRef<EventSource | null>(null)

  useEffect(() => {
    let reconnectTimer: ReturnType<typeof setTimeout>

    function connect() {
      const es = new EventSource('/api/events')
      esRef.current = es

      es.onopen = () => setConnected(true)

      es.onmessage = (event) => {
        try {
          const parsed: EngineData = JSON.parse(event.data)
          setData(parsed)
          setConnected(true)
        } catch {
          // ignore parse errors
        }
      }

      es.onerror = () => {
        setConnected(false)
        es.close()
        esRef.current = null
        reconnectTimer = setTimeout(connect, 2000)
      }
    }

    connect()

    return () => {
      clearTimeout(reconnectTimer)
      esRef.current?.close()
      esRef.current = null
    }
  }, [])

  return { data, connected }
}
