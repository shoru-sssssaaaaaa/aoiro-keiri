import { useEffect, useMemo, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import Icon from '../components/Icon'
import { GLOSSARY, GLOSSARY_GROUPS, glossaryKeys } from '../help/glossary'

/** はじめての人向けの使い方と用語集 */
export default function Guide() {
  const [q, setQ] = useState('')
  const location = useLocation()
  const keys = useMemo(() => glossaryKeys(), [])
  const hit = (k: string) => {
    const e = GLOSSARY[k]
    return q === '' || k.includes(q) || e.reading.includes(q) || e.short.includes(q)
  }

  // 用語のツールチップから来たときは、その用語までスクロールする
  useEffect(() => {
    const name = decodeURIComponent(location.hash.slice(1))
    if (name) document.getElementById(name)?.scrollIntoView({ block: 'start' })
  }, [location.hash])

  return (
    <section>
      <div className="page-head">
        <div>
          <h2>用語とつかい方</h2>
          <p>経理がはじめての人向けに、1年の流れと言葉の意味をまとめました</p>
        </div>
        <a className="button secondary" href="/manual" target="_blank" rel="noopener"><Icon name="book" size={18} />画面つきの使い方マニュアル</a>
      </div>

      <div className="card">
        <h2>1年の流れ</h2>
        <ol className="steps">
          <li><strong>年の初め: 期首残高を入れる</strong><span>「決算」画面で、1月1日時点の預金などの残高を入れます。2年目からはボタン1つで前年から繰り越せます。</span></li>
          <li><strong>家事按分を設定する（自宅で仕事をしている人）</strong><span>「家事按分」画面で、家賃・管理費・電気代などのうち仕事で使う割合を決めます。前年の決算書があれば読み込んで設定できます。</span></li>
          <li><strong>ふだん: 取引を登録する</strong><span>レシートを撮って「取引登録」から入れるか、銀行・カードの明細を「明細取込」でまとめて入れます。家賃なども、まずは全額をそのまま登録してOKです。</span></li>
          <li><strong>年末: 決算の仕訳を作る</strong><span>「家事按分」で私用分を振り替え、「決算」で減価償却の仕訳を作ります。</span></li>
          <li><strong>2〜3月: 申告する</strong><span>「決算書」の数字を見ながら、国税庁の確定申告書等作成コーナーに入力して e-Tax で提出します（3月15日まで。消費税は3月31日まで）。</span></li>
        </ol>
        <div className="row">
          <Link className="button" to="/new">取引を登録する</Link>
          <Link className="button secondary" to="/household">家事按分を設定する</Link>
        </div>
      </div>

      <div className="card">
        <div className="card-head">
          <h2>用語集</h2>
          <input type="search" placeholder="用語をさがす（例: 按分）" value={q} onChange={(e) => setQ(e.target.value)} style={{ maxWidth: 260 }} aria-label="用語をさがす" />
        </div>
        <p className="hint">画面の中で点線の下線と「?」が付いた言葉は、マウスを乗せるかタップすると説明が出ます。</p>
        {GLOSSARY_GROUPS.map((g) => {
          const items = keys.filter((k) => GLOSSARY[k].group === g && hit(k))
          if (items.length === 0) return null
          return (
            <div key={g}>
              <h3>{g}</h3>
              <dl className="glossary">
                {items.map((k) => (
                  <div key={k}>
                    <dt id={k}>{k}<small>{GLOSSARY[k].reading}</small></dt>
                    <dd>
                      <p>{GLOSSARY[k].short}</p>
                      {GLOSSARY[k].more && <p>{GLOSSARY[k].more}</p>}
                    </dd>
                  </div>
                ))}
              </dl>
            </div>
          )
        })}
        {keys.every((k) => !hit(k)) && <p className="hint">「{q}」に当てはまる用語はありません。</p>}
      </div>
    </section>
  )
}
