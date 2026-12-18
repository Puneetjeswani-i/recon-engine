import { useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Navigate, NavLink, Route, Routes } from 'react-router'
import { type Session } from './api'
import ApprovalsPage from './ApprovalsPage'
import BreakDetailPage from './BreakDetailPage'
import BreaksPage from './BreaksPage'
import LoginPage from './LoginPage'
import RunsPage from './RunsPage'
import RunSummaryPage from './RunSummaryPage'
import { SessionContext } from './session'

/**
 * The whole app. It holds the session in memory (option a): a page refresh forgets it and you log in
 * again, but no script can read the token out of browser storage.
 */
export default function App() {
  const [session, setSession] = useState<Session | null>(null)
  const queryClient = useQueryClient()

  if (session === null) {
    return <LoginPage onLoggedIn={setSession} />
  }

  function logOut() {
    queryClient.clear()     // the next user mustn't see the last user's data from the cache
    setSession(null)
  }

  return (
    <SessionContext.Provider value={session}>
      <header className="topbar">
        <nav>
          <strong>Recon Ops</strong>
          <NavLink to="/runs">Runs</NavLink>
          <NavLink to="/breaks">Breaks</NavLink>
          <NavLink to="/approvals">Approvals</NavLink>
        </nav>
        <span>
          {session.username} · {session.roles.join(', ')}
          <button className="link" onClick={logOut}>Log out</button>
        </span>
      </header>
      <main>
        {/* Like @GetMapping on a controller: which screen answers which URL. */}
        <Routes>
          <Route path="/" element={<Navigate to="/runs" replace />} />
          <Route path="/runs" element={<RunsPage />} />
          <Route path="/runs/:id" element={<RunSummaryPage />} />
          <Route path="/breaks" element={<BreaksPage />} />
          <Route path="/breaks/:id" element={<BreakDetailPage />} />
          <Route path="/approvals" element={<ApprovalsPage />} />
          <Route path="*" element={<p>Page not found.</p>} />
        </Routes>
      </main>
    </SessionContext.Provider>
  )
}
