// Adds two example strategies the first time the app opens, so the workflow can be explored at once.

import { api } from './api/client';
import { load, save } from './api/storage';
import { indicatorOperand, newCondition, newGroup, valueOperand } from './core/conditions';
import { defaultDefinition } from './core/defaults';
import { notify } from './notifications/store';

export async function seedExamples(): Promise<void> {
  if (load<boolean>('seeded', false)) return;
  save('seeded', true);
  try {
    const a = defaultDefinition();
    a.entry.long = newGroup('AND', [
      newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: { ...indicatorOperand('EMA'), params: { period: 50 } } }),
      newCondition('1D', { left: indicatorOperand('RSI'), cmp: 'crosses_above', right: valueOperand(40) }),
      newCondition('1D', { left: indicatorOperand('VOLUME'), cmp: 'gt', right: indicatorOperand('AVG_VOLUME') }),
    ]);
    a.exit = { ...a.exit, stopLoss: { type: 'atr', value: 2 }, target: { type: 'atr', value: 4 }, maxHoldBars: 15 };
    await api.strategies.create(
      { name: 'RSI pullback in uptrend', description: 'Buys when RSI turns up through 40 while price holds above the 50-day EMA on above-average volume.', tags: ['Pullback', 'Swing'] },
      a, { asDraft: false, changeNote: 'Example strategy' },
    );

    const b = defaultDefinition();
    b.entry.long = newGroup('AND', [
      newCondition('1D', { left: indicatorOperand('RSI'), cmp: 'gte', right: valueOperand(45) }),
      newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: indicatorOperand('EMA') }),
      newCondition('1D', { left: indicatorOperand('VOLUME'), cmp: 'gt', right: indicatorOperand('AVG_VOLUME') }),
      newGroup('OR', [
        newCondition('1D', { left: indicatorOperand('MACD', 'line'), cmp: 'crosses_above', right: indicatorOperand('MACD', 'signal') }),
        newCondition('1D', { left: indicatorOperand('STOCHRSI', 'k'), cmp: 'crosses_above', right: indicatorOperand('STOCHRSI', 'd') }),
      ]),
    ]);
    b.exit = { ...b.exit, stopLoss: { type: 'pct', value: 2 }, target: { type: 'pct', value: 5 }, trailing: { type: 'pct', value: 2, activateAfterPct: 2 }, maxHoldBars: 20 };
    await api.strategies.create(
      { name: 'MACD or Stoch RSI momentum', description: 'The example from the specification: RSI, EMA and volume filters with a MACD or Stoch RSI crossover trigger.', tags: ['Momentum'] },
      b, { asDraft: false, changeNote: 'Example strategy' },
    );
    notify({ level: 'info', topic: 'system', toast: false, title: 'Two example strategies were added', body: 'Open one, change a rule, or run a backtest to see the full workflow.', link: { label: 'My Strategies', href: '#strategies' } });
  } catch (e) {
    console.warn('Seeding examples failed', e);
  }
}
