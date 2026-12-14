import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';
import { InrPipe } from '../../shared/pipes/inr.pipe';

/** The platform's figures for an administrator, the institute's for its admin, and their own for everyone else. */
@Component({ selector:'app-reports', standalone:true, imports:[CommonModule,InrPipe],
  template:`
<div class="p-6">
  <h1 class="section-title">📊 Reports & Analytics</h1>
  @if(loading()){<div class="text-center text-slate-400 py-12">Loading…</div>}
  @else if(failed()){<div class="card text-sm">The report could not be loaded. Please try again.</div>}
  @if(dashboard(); as d){
    @if(d.scope==='platform'){
      <div class="grid grid-cols-2 sm:grid-cols-4 gap-4 mb-6">
        <div class="card text-center"><div class="text-2xl font-bold text-blue-400">{{d.totalUsers|number}}</div><div class="text-xs text-slate-400 mt-1">Total Users</div></div>
        <div class="card text-center"><div class="text-2xl font-bold text-gold">₹{{d.totalRevenue|inr:true}}</div><div class="text-xs text-slate-400 mt-1">Total Revenue</div></div>
        <div class="card text-center"><div class="text-2xl font-bold text-green-400">{{d.totalSubscriptions|number}}</div><div class="text-xs text-slate-400 mt-1">Active Subs</div></div>
        <div class="card text-center"><div class="text-2xl font-bold text-red-400">{{d.unusualAlerts|number}}</div><div class="text-xs text-slate-400 mt-1">Unusual Alerts</div></div>
      </div>
    } @else {
      <p class="text-sm text-slate-400 mb-4">{{d.scope==='institute' ? 'Figures for your institute.' : 'Your own figures.'}}</p>
      <div class="grid grid-cols-2 sm:grid-cols-4 gap-4 mb-6">
        @if(d.scope==='institute'){
          <div class="card text-center"><div class="text-2xl font-bold text-blue-400">{{d.totalUsers|number}}</div><div class="text-xs text-slate-400 mt-1">Users</div></div>
          <div class="card text-center"><div class="text-2xl font-bold text-green-400">{{d.activeUsers|number}}</div><div class="text-xs text-slate-400 mt-1">Active Users</div></div>
        }
        <div class="card text-center"><div class="text-2xl font-bold text-gold">{{d.paperTrades|number}}</div><div class="text-xs text-slate-400 mt-1">Paper Trades</div></div>
        <div class="card text-center"><div class="text-2xl font-bold text-blue-400">{{d.openTrades|number}}</div><div class="text-xs text-slate-400 mt-1">Open Paper Trades</div></div>
        <div class="card text-center"><div class="text-2xl font-bold text-green-400">{{d.journalEntries|number}}</div><div class="text-xs text-slate-400 mt-1">Journal Entries</div></div>
        <div class="card text-center"><div class="text-2xl font-bold text-gold">{{d.ownStrategies|number}}</div><div class="text-xs text-slate-400 mt-1">Saved Strategies</div></div>
      </div>
    }
  }
  @if(seesUsers()){
    <div class="card"><div class="card-header">👥 User Report</div>
      <div class="overflow-x-auto"><table class="table-base">
        <thead><tr><th>TR ID</th><th>Name</th><th>Type</th><th>Plan</th><th>Status</th><th>Created</th></tr></thead>
        <tbody>@for(u of users().slice(0,50);track u){
          <tr><td class="font-mono text-xs text-blue-300">{{u[1]}}</td>
            <td class="font-medium text-white">{{u[2]}}</td>
            <td class="text-xs capitalize">{{u[5]}}</td>
            <td><span class="badge badge-blue text-xs">{{u[6]}}</span></td>
            <td><span class="badge text-xs" [ngClass]="u[9]==='active'?'badge-green':'badge-yellow'">{{u[9]}}</span></td>
            <td class="text-xs text-slate-500">{{u[10]|slice:0:10}}</td></tr>
        }</tbody>
      </table></div>
    </div>
  }
</div>` })
export class ReportsComponent implements OnInit {
  loading=signal(true); failed=signal(false); dashboard=signal<any>(null); users=signal<any[]>([]);
  constructor(private api:ApiService,private access:AccessService){}
  seesUsers():boolean{return this.access.can('users.view')||this.access.can('user_hierarchy.view');}
  ngOnInit(){
    this.api.get<any>('/enterprise/reports/dashboard').subscribe({next:r=>{this.dashboard.set(r.data);this.loading.set(false);},
      error:()=>{this.failed.set(true);this.loading.set(false);}});
    if(this.seesUsers())this.api.get<any>('/enterprise/reports/user-report').subscribe({next:r=>this.users.set(r.data||[]),error:()=>{}});
  }
}
