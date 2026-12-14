import { NavLink, Route, Routes } from 'react-router-dom'
import TransactionForm from './pages/TransactionForm'
import JournalList from './pages/JournalList'
import Receipts from './pages/Receipts'
import Reports from './pages/Reports'
import Closing from './pages/Closing'
import BlueReturn from './pages/BlueReturn'
import JournalEditor from './pages/JournalEditor'
import Import from './pages/Import'

export default function App() {
  return (
    <>
      <header>
        <h1>青色経理</h1>
        <nav>
          <NavLink to="/" end>取引登録</NavLink>
          <NavLink to="/journal">仕訳帳</NavLink>
          <NavLink to="/import">明細取込</NavLink>
          <NavLink to="/receipts">証憑</NavLink>
          <NavLink to="/reports">集計</NavLink>
          <NavLink to="/closing">決算</NavLink>
          <NavLink to="/statement">決算書</NavLink>
        </nav>
      </header>
      <main>
        <Routes>
          <Route path="/" element={<TransactionForm />} />
          <Route path="/journal" element={<JournalList />} />
          <Route path="/journal/new" element={<JournalEditor />} />
          <Route path="/journal/:id" element={<JournalEditor />} />
          <Route path="/import" element={<Import />} />
          <Route path="/receipts" element={<Receipts />} />
          <Route path="/reports" element={<Reports />} />
          <Route path="/closing" element={<Closing />} />
          <Route path="/statement" element={<BlueReturn />} />
        </Routes>
      </main>
    </>
  )
}
