// Create / edit wizard state with debounced autosave of the working copy.

import { create } from 'zustand';
import { api, ApiError } from '../api/client';
import { load, remove, save } from '../api/storage';
import type { ValidationMessage } from '../types/backtest';
import type {
  GroupNode, StrategyDefinition, StrategyMeta, StrategySetup, Timeframe, TreeNode,
} from '../types/strategy';
import { defaultDefinition } from '../core/defaults';
import { tfRank } from '../core/timeframes';
import { notify } from '../notifications/store';
import { replaceRoute } from './router';

export const STEPS = ['Setup', 'Conditions', 'Entry rules', 'Exit & risk', 'Review'] as const;

type SaveState = 'idle' | 'pending' | 'saving' | 'saved' | 'error';
const NEW_DRAFT_KEY = 'newDraft';

interface EditorState {
  strategyId: string | null;
  meta: StrategyMeta;
  def: StrategyDefinition;
  step: number;
  versionNo: number;
  saveState: SaveState;
  lastSavedAt: string | null;
  serverErrors: ValidationMessage[];
  busy: boolean;
  loadNew: () => void;
  loadExisting: (id: string) => Promise<boolean>;
  discardNewDraft: () => void;
  setMeta: (patch: Partial<StrategyMeta>) => void;
  setSetup: (patch: Partial<StrategySetup>) => void;
  setDef: (fn: (d: StrategyDefinition) => StrategyDefinition) => void;
  setStep: (s: number) => void;
  /** Step to show once the editor screen has loaded (set by the menu before navigating). */
  requestedStep: number | null;
  requestStep: (s: number | null) => void;
  consumeRequestedStep: () => void;
  save: (opts: { asDraft: boolean; changeNote?: string }) => Promise<string | null>;
}

const emptyMeta = (): StrategyMeta => ({ name: '', description: '', tags: [] });

let timer: ReturnType<typeof setTimeout> | null = null;

/** Keeps conditions at or above the strategy timeframe when it changes. */
function retimeTree(g: GroupNode, oldTf: Timeframe, newTf: Timeframe): GroupNode {
  const fix = (n: TreeNode): TreeNode => {
    if (n.type === 'group') return { ...n, items: n.items.map(fix) };
    const tf = n.tf === oldTf || tfRank(n.tf) < tfRank(newTf) ? newTf : n.tf;
    return { ...n, tf, candle: tf === newTf ? n.candle : 'completed' };
  };
  return fix(g) as GroupNode;
}

export const useEditor = create<EditorState>((set, get) => {
  const scheduleAutosave = () => {
    set({ saveState: 'pending' });
    if (timer) clearTimeout(timer);
    timer = setTimeout(async () => {
      const { strategyId, meta, def } = get();
      set({ saveState: 'saving' });
      try {
        if (strategyId) await api.strategies.saveDraft(strategyId, meta, def);
        else save(NEW_DRAFT_KEY, { meta, def, at: new Date().toISOString() });
        set({ saveState: 'saved', lastSavedAt: new Date().toISOString() });
      } catch {
        set({ saveState: 'error' });
      }
    }, 800);
  };

  return {
    strategyId: null,
    meta: emptyMeta(),
    def: defaultDefinition(),
    step: 0,
    versionNo: 0,
    saveState: 'idle',
    lastSavedAt: null,
    serverErrors: [],
    busy: false,

    loadNew() {
      if (timer) clearTimeout(timer);
      const draft = load<{ meta: StrategyMeta; def: StrategyDefinition; at: string } | null>(NEW_DRAFT_KEY, null);
      set({
        strategyId: null, meta: draft?.meta ?? emptyMeta(), def: draft?.def ?? defaultDefinition(), step: 0, versionNo: 0,
        saveState: draft ? 'saved' : 'idle', lastSavedAt: draft?.at ?? null, serverErrors: [],
      });
    },

    discardNewDraft() {
      remove(NEW_DRAFT_KEY);
      set({ meta: emptyMeta(), def: defaultDefinition(), step: 0, saveState: 'idle', lastSavedAt: null, serverErrors: [] });
    },

    async loadExisting(id) {
      if (timer) clearTimeout(timer);
      try {
        const { strategy, version } = await api.strategies.get(id);
        const def = strategy.draft ?? version?.definition ?? defaultDefinition();
        set({
          strategyId: id, meta: { name: strategy.name, description: strategy.description, tags: strategy.tags },
          def, step: 0, versionNo: strategy.currentVersionNo, saveState: strategy.draft ? 'saved' : 'idle',
          lastSavedAt: strategy.draft ? strategy.updatedAt : null, serverErrors: [],
        });
        return true;
      } catch (e) {
        notify({ level: 'error', topic: 'strategy', title: 'Could not open strategy', body: (e as Error).message, inbox: false });
        return false;
      }
    },

    setMeta(patch) { set({ meta: { ...get().meta, ...patch }, serverErrors: [] }); scheduleAutosave(); },

    setSetup(patch) {
      const d = get().def;
      const oldTf = d.setup.timeframe;
      const setup = { ...d.setup, ...patch };
      let def: StrategyDefinition = { ...d, setup };
      if (patch.timeframe && patch.timeframe !== oldTf) {
        const tf = patch.timeframe;
        def = {
          ...def,
          entry: { ...def.entry, long: retimeTree(def.entry.long, oldTf, tf), short: retimeTree(def.entry.short, oldTf, tf) },
          exit: { ...def.exit, indicatorExitLong: retimeTree(def.exit.indicatorExitLong, oldTf, tf), indicatorExitShort: retimeTree(def.exit.indicatorExitShort, oldTf, tf) },
        };
      }
      set({ def, serverErrors: [] });
      scheduleAutosave();
    },

    setDef(fn) { set({ def: fn(get().def), serverErrors: [] }); scheduleAutosave(); },

    setStep(step) { set({ step: Math.max(0, Math.min(STEPS.length - 1, step)) }); },

    requestedStep: null,
    requestStep(requestedStep) { set({ requestedStep }); },
    consumeRequestedStep() {
      const r = get().requestedStep;
      if (r !== null) set({ step: Math.max(0, Math.min(STEPS.length - 1, r)), requestedStep: null });
    },

    async save({ asDraft, changeNote }) {
      if (timer) { clearTimeout(timer); timer = null; }
      const { strategyId, meta, def } = get();
      set({ busy: true, serverErrors: [] });
      try {
        if (!strategyId) {
          const s = await api.strategies.create(meta, def, { asDraft, changeNote });
          remove(NEW_DRAFT_KEY);
          set({ strategyId: s.id, versionNo: s.currentVersionNo, saveState: 'saved', lastSavedAt: s.updatedAt });
          notify({
            level: 'success', topic: 'strategy',
            title: asDraft ? `Draft saved: ${s.name}` : `Strategy saved: ${s.name} v${s.currentVersionNo}`,
            link: { label: 'My Strategies', href: '#strategies' },
          });
          replaceRoute(`#create-${s.id}`);
          return s.id;
        }
        if (asDraft) {
          const s = await api.strategies.saveDraft(strategyId, meta, def);
          set({ saveState: 'saved', lastSavedAt: s.updatedAt });
          notify({ level: 'success', topic: 'strategy', title: `Draft saved: ${s.name}`, inbox: false });
          return s.id;
        }
        const r = await api.strategies.saveVersion(strategyId, meta, def, changeNote ?? '');
        set({ versionNo: r.version.versionNo, saveState: 'saved', lastSavedAt: r.strategy.updatedAt });
        notify({
          level: 'success', topic: 'strategy',
          title: r.created ? `Saved ${r.strategy.name} as v${r.version.versionNo}` : `No changes since v${r.version.versionNo}`,
          body: r.created ? (changeNote || undefined) : 'The current version is unchanged.',
          inbox: r.created,
        });
        return r.strategy.id;
      } catch (e) {
        const details = e instanceof ApiError ? e.details : [];
        set({ serverErrors: details, saveState: 'error' });
        notify({
          level: 'error', topic: 'strategy', inbox: false, title: 'Could not save the strategy',
          body: details.find((d) => d.level === 'error')?.message ?? (e as Error).message,
        });
        return null;
      } finally {
        set({ busy: false });
      }
    },
  };
});
