import { createContext, useContext } from 'react'
import { type Session } from './api'

/**
 * Makes the logged-in session available to every screen without passing it down by hand, a bit like
 * SecurityContextHolder in Spring. App puts it in; any screen calls useSession() to get it.
 */
export const SessionContext = createContext<Session | null>(null)

export function useSession(): Session {
  const session = useContext(SessionContext)
  if (session === null) {
    throw new Error('useSession() used outside a logged-in screen')
  }
  return session
}

export function hasRole(session: Session, ...roles: string[]): boolean {
  return roles.some((role) => session.roles.includes(role))
}
