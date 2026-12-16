import { useEffect, useMemo, useState } from 'react';
import { validateDefinition, validateMeta } from '../../core/validation';
import { navigate } from '../../store/router';
import { STEPS, useEditor } from '../../store/editor';
import { timeAgo } from '../format';
import { Alert } from '../components/common';
import { Icon } from '../components/Icon';
import { ConditionsStep, EntryStep, ExitStep, ReviewStep, SetupStep, stepOfPath } from './Steps';

export function CreateStrategy({ id }: { id?: string }) {
  const ed = useEditor();
  const [loaded, setLoaded] = useState<string | null>(null);
  const [changeNote, setChangeNote] = useState('');
  const [restored, setRestored] = useState(false);

  useEffect(() => {
    const key = id ?? 'new';
    if (loaded === key || (id && ed.strategyId === id)) { ed.consumeRequestedStep(); setLoaded(key); return; }
    if (id) {
      void ed.loadExisting(id).then((ok) => { if (!ok) navigate('#strategies'); ed.consumeRequestedStep(); setLoaded(key); });
    } else {
      ed.loadNew();
      ed.consumeRequestedStep();
      setRestored(!!useEditor.getState().lastSavedAt);
      setLoaded(key);
    }
    setChangeNote('');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [id]);

  const messages = useMemo(() => {
    const local = [...validateMeta(ed.meta), ...validateDefinition(ed.def)];
    const seen = new Set(local.map((m) => `${m.code}|${m.path}|${m.message}`));
    return [...local, ...ed.serverErrors.filter((m) => !seen.has(`${m.code}|${m.path}|${m.message}`))];
  }, [ed.meta, ed.def, ed.serverErrors]);
  const errorsByStep = useMemo(() => {
    const c = [0, 0, 0, 0, 0];
    for (const m of messages) if (m.level === 'error') c[stepOfPath(m.path)]++;
    return c;
  }, [messages]);
  const errorCount = messages.filter((m) => m.level === 'error').length;

  if (loaded !== (id ?? 'new')) return <div className="empty"><span className="spinner" /> Loading strategy…</div>;

  const save = async (andBacktest: boolean) => {
    const sid = await ed.save({ asDraft: false, changeNote });
    if (sid) { setChangeNote(''); if (andBacktest) navigate(`#backtest-${sid}`); }
  };
  const saveDraft = async () => { await ed.save({ asDraft: true }); };
  const step = ed.step;
  const saveLabel = ed.saveState === 'saving' ? 'Saving…' : ed.saveState === 'pending' ? 'Unsaved changes' : ed.saveState === 'error' ? 'Autosave failed' : ed.lastSavedAt ? `Draft autosaved ${timeAgo(ed.lastSavedAt)}` : ed.versionNo ? `Saved as v${ed.versionNo}` : 'Not saved yet';

  return (
    <div>
      <div className="page-head">
        <div>
          <h1>{ed.strategyId ? `Edit: ${ed.meta.name || 'Untitled strategy'}` : 'Create strategy'}</h1>
          <p>{ed.strategyId ? (ed.versionNo ? `Current version v${ed.versionNo}. Saving a change creates a new version.` : 'Draft – not saved as a version yet.') : 'Build entry and exit rules from dropdowns. Your work autosaves as a draft.'}</p>
        </div>
        <span className="save-state" aria-live="polite">{ed.saveState === 'saving' ? <span className="spinner" /> : <Icon name={ed.saveState === 'error' ? 'alert' : 'check'} size={14} />}{saveLabel}</span>
      </div>

      {restored && !ed.strategyId && (
        <div style={{ marginBottom: 12 }}>
          <Alert level="info" title="Unsaved draft restored">
            <span>We kept the strategy you were building. </span>
            <button className="btn btn-sm btn-ghost" style={{ padding: 0, height: 'auto', color: 'var(--accent)' }}
              onClick={() => { ed.discardNewDraft(); setRestored(false); }}>Start over instead</button>
          </Alert>
        </div>
      )}

      <nav className="stepper" aria-label="Wizard steps">
        {STEPS.map((label, i) => (
          <button key={label} className={`step${i === step ? ' active' : ''}${i < step && !errorsByStep[i] ? ' done' : ''}${errorsByStep[i] && i !== step ? ' has-error' : ''}`}
            aria-current={i === step ? 'step' : undefined} onClick={() => ed.setStep(i)}>
            <span className="dot">{errorsByStep[i] && i !== step ? '!' : i < step ? <Icon name="check" size={12} /> : i + 1}</span>
            {label}
            {errorsByStep[i] > 0 && <span className="sr-only">, {errorsByStep[i]} errors</span>}
          </button>
        ))}
      </nav>

      {step === 0 && <SetupStep messages={messages} />}
      {step === 1 && <ConditionsStep messages={messages} />}
      {step === 2 && <EntryStep messages={messages} />}
      {step === 3 && <ExitStep messages={messages} />}
      {step === 4 && <ReviewStep messages={messages} changeNote={changeNote} setChangeNote={setChangeNote} />}

      <div className="wizard-foot">
        <button className="btn" onClick={() => ed.setStep(step - 1)} disabled={step === 0}><Icon name="back" />Back</button>
        <span style={{ flex: 1 }} />
        {errorCount > 0 && step < 4 && <span className="small neg" style={{ marginRight: 4 }}>{errorCount} issue{errorCount > 1 ? 's' : ''}</span>}
        <button className="btn" onClick={saveDraft} disabled={ed.busy || !ed.meta.name.trim()} title={!ed.meta.name.trim() ? 'Name the strategy first' : undefined}>Save draft</button>
        {step < 4 ? (
          <button className="btn btn-primary" onClick={() => ed.setStep(step + 1)}>Next<Icon name="chevron" /></button>
        ) : (
          <>
            <button className="btn" onClick={() => save(false)} disabled={ed.busy || errorCount > 0}>Save</button>
            <button className="btn btn-primary" onClick={() => save(true)} disabled={ed.busy || errorCount > 0}>{ed.busy ? <span className="spinner" /> : <Icon name="play" />}Save & backtest</button>
          </>
        )}
      </div>
    </div>
  );
}
