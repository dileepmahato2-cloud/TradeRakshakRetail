import { Routes } from '@angular/router';
import { authGuard } from './core/guards/auth.guard';
import { homeGuard, permissionGuard } from './core/guards/access.guard';

export const routes: Routes = [
  // The server says which page each login starts on.
  { path: '', pathMatch: 'full', canActivate: [authGuard, homeGuard], children: [] },
  { path: 'login',    loadComponent: () => import('./features/auth/login/login.component').then(m => m.LoginComponent) },
  { path: 'register', loadComponent: () => import('./features/auth/register/register.component').then(m => m.RegisterComponent) },
  { path: 'change-password', canActivate: [authGuard], loadComponent: () => import('./features/auth/change-password/change-password.component').then(m => m.ChangePasswordComponent) },
  {
    path: '',
    canActivate: [authGuard],
    // Each page names the permission it needs in data.perm; one without it is for administrators.
    canActivateChild: [permissionGuard],
    children: [
      { path: 'home', data: { perm: '' }, loadComponent: () => import('./features/home/home.component').then(m => m.HomeComponent) },
      { path: 'permissions', data: { perm: 'permissions.view' }, loadComponent: () => import('./features/permissions/permissions.component').then(m => m.PermissionsComponent) },
      { path: 'facilitators', data: { perm: 'facilitators.view', kind: 'facilitators' }, loadComponent: () => import('./features/institute/people.component').then(m => m.PeopleComponent) },
      { path: 'students', data: { perm: 'students.view', kind: 'students' }, loadComponent: () => import('./features/institute/people.component').then(m => m.PeopleComponent) },
      { path: 'my-students', data: { perm: 'my_students.view', kind: 'mine' }, loadComponent: () => import('./features/institute/people.component').then(m => m.PeopleComponent) },
      { path: 'mapping', data: { perm: 'mapping.view' }, loadComponent: () => import('./features/institute/mapping.component').then(m => m.MappingComponent) },
      { path: 'institutes', data: { perm: 'users.view' }, loadComponent: () => import('./features/institute/institutes.component').then(m => m.InstitutesComponent) },
      { path: 'qualified-stocks', data: { perm: 'qualified_stocks.view' }, loadComponent: () => import('./features/qualified-stocks/qualified-stocks.component').then(m => m.QualifiedStocksComponent) },
      { path: 'login-activity', data: { perm: 'login_activity.view', view: 'logins' }, loadComponent: () => import('./features/activity/activity.component').then(m => m.ActivityComponent) },
      { path: 'audit-log', data: { perm: 'audit_log.view', view: 'audit' }, loadComponent: () => import('./features/activity/activity.component').then(m => m.ActivityComponent) },
      { path: 'sector-intelligence', loadComponent: () => import('./features/sector-intelligence/sector-intelligence.component').then(m => m.SectorIntelligenceComponent) },
      { path: 'screener',            loadComponent: () => import('./features/screener/screener.component').then(m => m.ScreenerComponent) },
      { path: 'strategy',            loadComponent: () => import('./features/strategy/strategy.component').then(m => m.StrategyComponent) },
      { path: 'backtesting',         loadComponent: () => import('./features/backtesting/backtesting.component').then(m => m.BacktestingComponent) },
      { path: 'trading',             data: { perm: 'trading.view' }, loadComponent: () => import('./features/trading/trading.component').then(m => m.TradingComponent) },
      { path: 'paper',               loadComponent: () => import('./features/paper-trading/paper-trading.component').then(m => m.PortfolioComponent) },
      { path: 'pnl',                 data: { perm: 'pnl.view' }, loadComponent: () => import('./features/pnl/pnl-dashboard.component').then(m => m.PnlDashboardComponent) },
      // Trade Journal: four pages of one component; `view` says which.
      { path: 'journal', data: { perm: 'journal.view' }, children: [
        { path: '', redirectTo: 'all', pathMatch: 'full' },
        ...([['all', 'journal.view'], ['open', 'journal.view'], ['record', 'journal.create'], ['sync', 'broker.view']] as const).map(([view, perm]) => ({ path: view, data: { view, perm },
          loadComponent: () => import('./features/journal/journal.component').then(m => m.JournalComponent) })),
      ]},
      { path: 'auto-trade',          data: { perm: 'auto_trade.view' }, loadComponent: () => import('./features/auto-trade/auto-trade.component').then(m => m.AutoTradeComponent) },
      { path: 'watchlist',           loadComponent: () => import('./features/watchlist/watchlist.component').then(m => m.WatchlistComponent) },
      { path: 'options',             loadComponent: () => import('./features/options/options.component').then(m => m.OptionsComponent) },
      { path: 'data',                data: { perm: 'data_warehouse.view' }, loadComponent: () => import('./features/data-management/data-management.component').then(m => m.DataManagementComponent) },
      { path: 'stocks',              loadComponent: () => import('./features/stocks/stocks.component').then(m => m.StocksComponent) },
      { path: 'checklist',           loadComponent: () => import('./features/checklist/checklist.component').then(m => m.ChecklistComponent) },
      { path: 'events',              data: { perm: 'events.view' }, loadComponent: () => import('./features/events/events.component').then(m => m.EventsComponent) },
      { path: 'broker',              data: { perm: 'broker.view' }, loadComponent: () => import('./features/broker/broker.component').then(m => m.BrokerComponent) },
      { path: 'competitions',        loadComponent: () => import('./features/competitions/competitions.component').then(m => m.CompetitionsComponent) },
      { path: 'subscription',        loadComponent: () => import('./features/subscription/subscription.component').then(m => m.SubscriptionComponent) },
      { path: 'pricing',             loadComponent: () => import('./features/billing/pricing.component').then(m => m.PricingComponent) },
      { path: 'billing',             loadComponent: () => import('./features/billing/billing.component').then(m => m.BillingComponent) },
      { path: 'profile',             data: { perm: 'profile.view' }, loadComponent: () => import('./features/profile/profile.component').then(m => m.ProfileComponent) },
      { path: 'reports',             data: { perm: 'reports.view' }, loadComponent: () => import('./features/reports/reports.component').then(m => m.ReportsComponent) },
      { path: 'issues',              data: { perm: 'issues.view' }, loadComponent: () => import('./features/issues/issues.component').then(m => m.IssuesComponent) },
      { path: 'feedback',            data: { perm: 'feedback.view' }, loadComponent: () => import('./features/feedback/feedback.component').then(m => m.FeedbackComponent) },
      { path: 'user-hierarchy',      data: { perm: 'user_hierarchy.view' }, loadComponent: () => import('./features/user-hierarchy/user-hierarchy.component').then(m => m.UserHierarchyComponent) },

      // ── Admin Feature Config ────────────────────────────────────────────────
      { path: 'admin/feature-config', data: { perm: 'system.view' }, loadComponent: () => import('./features/admin-feature-config/admin-feature-config.component').then(m => m.AdminFeatureConfigComponent) },
      // ── User Notification Settings ──────────────────────────────────────────
      { path: 'notifications',        loadComponent: () => import('./features/notification-settings/notification-settings.component').then(m => m.NotificationSettingsComponent) },

      // ── Technical Indicator Engine Settings ─────────────────────────────────
      { path: 'indicator-settings',   data: { perm: 'indicator.view' }, loadComponent: () => import('./features/indicator-settings/indicator-settings.component').then(m => m.IndicatorSettingsComponent) },

      // ── Enterprise Modules ───────────────────────────────────────────────────
      { path: 'portfolio',           loadComponent: () => import('./features/paper-trading/paper-trading.component').then(m => m.PortfolioComponent) },

      // ── Stock Upload & Performance Tracker
      { path: 'stock-tracker', data: { perm: 'stock_upload.view' }, loadComponent: () => import('./features/stock-tracker/stock-tracker.component').then(m => m.StockTrackerComponent) },

      // ── Stock Tracker Dashboard (separate from upload)
      { path: 'tracker-dashboard', data: { perm: 'stock_upload.view' }, loadComponent: () => import('./features/tracker-dashboard/tracker-dashboard.component').then(m => m.TrackerDashboardComponent) },

      // ── Future & Option: F&O Volume Sell Signals (moved from the Stock Tracker Dashboard)
      { path: 'futures-options', data: { perm: 'fno_signals.view' }, loadComponent: () => import('./features/futures-options/fno-volume-sell.component').then(m => m.FnoVolumeSellComponent) },

      // ── Market Breadth Dashboard
      { path: 'market-breadth', data: { perm: 'tracker.view' }, loadComponent: () => import('./features/market-breadth/market-breadth.component').then(m => m.MarketBreadthComponent) },

      // ── Stock Ranking Engine ────────────────────────────────────────────────
      { path: 'stock-ranking',         loadComponent: () => import('./features/stock-ranking/stock-ranking.component').then(m => m.StockRankingComponent) },

      // ── Strategy Builder ────────────────────────────────────────────────────
      // The grouped canvas is the Strategy Builder. The text-conversion workspace it replaced
      // is kept at /classic rather than deleted: pasting Chartink or plain English and having it
      // converted is a real feature the canvas does not have.
      // Chartink-style scanner builder. The earlier canvas (with Backtest, Monte Carlo and alerts)
      // lives on at /strategy-builder/canvas, linked from the builder's header.
      { path: 'strategy-builder',              data: { perm: 'my_logic.view' }, loadComponent: () => import('./features/strategy-builder/scanner-builder.component').then(m => m.ScannerBuilderComponent) },
      { path: 'strategy-builder/canvas',       data: { perm: 'strategy_tester.view' }, loadComponent: () => import('./features/strategy-builder/strategy-canvas.component').then(m => m.StrategyCanvasComponent) },
      { path: 'strategy-builder/classic',      data: { perm: 'strategy_tester.view' }, loadComponent: () => import('./features/strategy-builder/strategy-hub.component').then(m => m.StrategyHubComponent) },
      { path: 'strategy-tester',               data: { perm: 'strategy_tester.view' }, loadComponent: () => import('./features/strategy-builder/strategy-tester.component').then(m => m.StrategyTesterComponent) },
      { path: 'strategy-builder/simple',       redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/advanced',     redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/ai',           redirectTo: 'strategy-builder/canvas', pathMatch: 'full' },
      { path: 'strategy-builder/backtest/:id', redirectTo: 'strategy-builder/canvas' },
      { path: 'strategy-builder/backtesting',  redirectTo: 'strategy-builder/canvas', pathMatch: 'full' },
      { path: 'strategy-builder/my-strategies',redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/marketplace',  redirectTo: 'strategy-builder/canvas', pathMatch: 'full' },
      { path: 'strategy-builder/live-alerts',  redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/performance',  redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/versions',     redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/optimization', redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/visual',       redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/paper',        redirectTo: 'strategy-builder', pathMatch: 'full' },
      { path: 'strategy-builder/edit/:id',     redirectTo: 'strategy-builder' },

      // ── System Settings (Admin) ─────────────────────────────────────────────
      { path: 'system-settings',     data: { perm: 'system.view' }, loadComponent: () => import('./features/system-settings/system-settings.component').then(m => m.SystemSettingsComponent) },

      // Admin routes
      { path: 'users',               data: { perm: 'users.view' }, loadComponent: () => import('./features/users/users.component').then(m => m.UsersComponent) },
      { path: 'agents',              loadComponent: () => import('./features/agents/agents.component').then(m => m.AgentsComponent) },
      { path: 'ml-engine',           loadComponent: () => import('./features/ml-engine/ml-engine.component').then(m => m.MlEngineComponent) },
      { path: 'admin/unusual-alerts',data: { perm: 'unusual_alerts.view' }, loadComponent: () => import('./features/unusual-alerts/unusual-alerts.component').then(m => m.UnusualAlertsComponent) },
      { path: 'communication',       loadComponent: () => import('./features/communication/communication.component').then(m => m.CommunicationComponent) },
      { path: 'project-health',      data: { perm: 'system.view' }, loadComponent: () => import('./features/project-health/project-health.component').then(m => m.ProjectHealthComponent) },
    ]
  },
  { path: '**', redirectTo: '' }
];
