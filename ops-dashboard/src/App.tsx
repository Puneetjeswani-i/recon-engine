import { useState } from 'react'
import { type Session } from './api'
import LoginPage from './LoginPage'

/**
 * The whole app. It holds the session in memory (option a): a page refresh forgets it and you log in
 * again, but no script can read the token out of browser storage.
 */
export default function App() {
  const [session, setSession] = useState<Session | null>(null)

  if (session === null) {
    return <LoginPage onLoggedIn={setSession} />
  }

  return (
    <>
      <header className="topbar">
        <strong>Recon Ops</strong>
        <span>
          {session.username} · {session.roles.join(', ')}
          <button className="link" onClick={() => setSession(null)}>Log out</button>
        </span>
      </header>
      <main>
        <p>Logged in. Screens come in the next steps.</p>
      </main>
    </>
  )
}
