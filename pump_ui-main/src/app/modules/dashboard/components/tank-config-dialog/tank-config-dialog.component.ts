import { Component, Inject, OnInit } from '@angular/core';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { forkJoin } from 'rxjs';
import { UserServiceService } from 'app/services/user-service.service';
import { NotificationService } from 'app/services/notification.service';

@Component({
  selector: 'app-tank-config-dialog',
  templateUrl: './tank-config-dialog.component.html',
  styleUrls: ['./tank-config-dialog.component.css']
})
export class TankConfigDialogComponent implements OnInit {

  tanks: any[] = [];
  userId: string = '';
  isLoading: boolean = false;
  isSaving: boolean = false;
  hasSavedChanges: boolean = false;
  showAddForm: boolean = false;
  newTank: any = {
    fuelType: 'petrol',
    tankName: '',
    tankCapacity: 20000,
    warningLimit: 6000,
    criticalLimit: 3000
  };

  constructor(
    public dialogRef: MatDialogRef<TankConfigDialogComponent>,
    @Inject(MAT_DIALOG_DATA) public data: any,
    private userService: UserServiceService,
    private notificationService: NotificationService
  ) { }

  ngOnInit(): void {
    this.userId = this.data?.userId || localStorage.getItem('userId') || '';
    this.loadConfigurations();
  }

  loadConfigurations(): void {
    this.isLoading = true;
    this.userService.getTankConfigs(this.userId).subscribe(
      (res: any[]) => {
        this.isLoading = false;
        if (res && res.length > 0) {
          this.tanks = res.map(t => this.normalizeTank(t));
        } else if (this.data?.tanks && this.data.tanks.length > 0) {
          this.tanks = this.data.tanks.map((t: any) => this.normalizeTank(t));
        }
      },
      (err) => {
        this.isLoading = false;
        console.error('Error loading tank configs', err);
        if (this.data?.tanks && this.data.tanks.length > 0) {
          this.tanks = this.data.tanks.map((t: any) => this.normalizeTank(t));
        }
      }
    );
  }

  normalizeTank(tank: any): any {
    const fuel = (tank.fuelType || '').toLowerCase();
    const defaultCapacity = (fuel.includes('xp') || fuel.includes('power')) ? 10000 : 20000;
    const defaultCritical = (fuel.includes('xp') || fuel.includes('power')) ? 1500 : 3000;
    const defaultWarning = (fuel.includes('xp') || fuel.includes('power')) ? 3000 : 6000;

    const cap = Number(tank.tankCapacity || tank.capacity) || defaultCapacity;

    // Resolve Critical Limit in Litres
    let crit = Number(tank.criticalLimit);
    if (tank.criticalLimit === undefined || tank.criticalLimit === null || isNaN(crit)) {
      if (tank.alertLevel !== undefined && tank.alertLevel !== null) {
        crit = Number(tank.alertLevel);
        // If legacy percentage <= 100, convert to Litres
        if (crit > 0 && crit <= 100) {
          crit = Math.round((cap * crit) / 100);
        }
      } else {
        crit = defaultCritical;
      }
    } else if (crit > 0 && crit <= 100) {
      // Legacy percentage conversion
      crit = Math.round((cap * crit) / 100);
    }

    // Resolve Warning Limit in Litres
    let warn = Number(tank.warningLimit);
    if (tank.warningLimit === undefined || tank.warningLimit === null || isNaN(warn)) {
      const rawMin = tank.minStockLevel !== undefined ? tank.minStockLevel : tank.minimumStock;
      if (rawMin !== undefined && rawMin !== null) {
        warn = Number(rawMin);
        // If legacy percentage <= 100, convert to Litres
        if (warn > 0 && warn <= 100) {
          warn = Math.round((cap * warn) / 100);
        }
      } else {
        warn = defaultWarning;
      }
    } else if (warn > 0 && warn <= 100) {
      // Legacy percentage conversion
      warn = Math.round((cap * warn) / 100);
    }

    return {
      id: tank.id ?? tank.tankId ?? null,
      pumpId: tank.pumpId,
      userId: this.userId,
      fuelType: tank.fuelType || 'petrol',
      tankName: tank.tankName || (fuel.includes('diesel') ? 'Diesel Tank' : 'Petrol Tank'),
      tankCapacity: cap,
      capacity: cap,
      criticalLimit: crit,
      warningLimit: warn,
      active: tank.active !== undefined ? tank.active : true
    };
  }

  private validateTankPayload(tank: any): any | null {
    const cap = Number(tank.tankCapacity || tank.capacity);
    const crit = Number(tank.criticalLimit);
    const warn = Number(tank.warningLimit);
    const name = (tank.tankName || '').trim();

    if (!name) {
      this.notificationService.failure('Tank name is required.');
      return null;
    }
    if (!cap || cap <= 0) {
      this.notificationService.failure('Tank capacity must be greater than 0 Litres.');
      return null;
    }
    if (isNaN(crit) || crit < 0) {
      this.notificationService.failure('Critical limit must be 0 or greater.');
      return null;
    }
    if (crit >= cap) {
      this.notificationService.failure(`Critical limit (${crit} L) must be strictly less than capacity (${cap} L).`);
      return null;
    }
    if (isNaN(warn) || warn <= crit) {
      this.notificationService.failure(`Warning limit (${warn} L) must be strictly greater than critical limit (${crit} L).`);
      return null;
    }
    if (warn >= cap) {
      this.notificationService.failure(`Warning limit (${warn} L) must be strictly less than capacity (${cap} L).`);
      return null;
    }

    return {
      id: tank.id || null,
      pumpId: tank.pumpId || null,
      userId: this.userId,
      fuelType: (tank.fuelType || 'petrol').toLowerCase(),
      tankName: name,
      tankCapacity: cap,
      capacity: cap,
      criticalLimit: crit,
      alertLevel: crit,
      warningLimit: warn,
      minStockLevel: warn,
      active: true
    };
  }

  canDeactivateTank(tank: any): boolean {
    if (!tank?.id) return false;
    const sameFuel = this.tanks.filter(t => (t.fuelType || '').toLowerCase() === (tank.fuelType || '').toLowerCase());
    const ft = (tank.fuelType || '').toLowerCase();
    if (ft === 'petrol' || ft === 'diesel') {
      return sameFuel.length > 1;
    }
    return true;
  }

  onNewFuelTypeChange(): void {
    const fuel = (this.newTank.fuelType || '').toLowerCase();
    const isExtra = fuel.includes('xp') || fuel.includes('power');
    const count = this.tanks.filter(t => (t.fuelType || '').toLowerCase() === fuel).length + 1;
    const baseLabel = fuel === 'petrol' ? 'Petrol Tank'
      : fuel === 'diesel' ? 'Diesel Tank'
      : fuel === 'xppetrol' ? 'XP Petrol Tank'
      : 'Power Diesel Tank';
    this.newTank.tankName = `${baseLabel} ${count}`;
    this.newTank.tankCapacity = isExtra ? 10000 : 20000;
    this.newTank.warningLimit = isExtra ? 3000 : 6000;
    this.newTank.criticalLimit = isExtra ? 1500 : 3000;
  }

  toggleAddForm(): void {
    this.showAddForm = !this.showAddForm;
    if (this.showAddForm) {
      this.onNewFuelTypeChange();
    }
  }

  addNewTank(): void {
    const payload = this.validateTankPayload(this.newTank);
    if (!payload) return;

    this.isSaving = true;
    this.userService.saveTankConfig(payload).subscribe({
      next: () => {
        this.isSaving = false;
        this.hasSavedChanges = true;
        this.showAddForm = false;
        this.notificationService.success(`${payload.tankName} added successfully.`);
        this.loadConfigurations();
      },
      error: (err) => {
        this.isSaving = false;
        const msg = err?.error?.message || err?.error || 'Failed to add new tank.';
        this.notificationService.failure(msg);
      }
    });
  }

  deactivateTank(tank: any): void {
    if (!tank?.id || !this.canDeactivateTank(tank)) return;
    this.isSaving = true;
    this.userService.deactivateTankConfig(tank.id, this.userId).subscribe({
      next: () => {
        this.isSaving = false;
        this.hasSavedChanges = true;
        this.notificationService.success(`${tank.tankName} removed from active tanks.`);
        this.loadConfigurations();
      },
      error: (err) => {
        this.isSaving = false;
        const msg = err?.error?.message || err?.error || 'Failed to deactivate tank.';
        this.notificationService.failure(msg);
      }
    });
  }

  saveTank(tank: any): void {
    const payload = this.validateTankPayload(tank);
    if (!payload) return;

    this.isSaving = true;
    this.userService.saveTankConfig(payload).subscribe({
      next: (res) => {
        this.isSaving = false;
        this.hasSavedChanges = true;
        if (res?.data?.id) {
          tank.id = res.data.id;
        }
        this.notificationService.success(`${tank.tankName || tank.fuelType} configuration saved successfully.`);
      },
      error: (err) => {
        this.isSaving = false;
        const msg = err?.error?.message || err?.error || 'Failed to save tank configuration.';
        this.notificationService.failure(msg);
      }
    });
  }

  saveAllAndClose(): void {
    if (!this.tanks || this.tanks.length === 0) {
      this.dialogRef.close(this.hasSavedChanges);
      return;
    }
    const payloads: any[] = [];
    for (const tank of this.tanks) {
      const payload = this.validateTankPayload(tank);
      if (!payload) return;
      payloads.push(payload);
    }

    this.isSaving = true;
    forkJoin(payloads.map(p => this.userService.saveTankConfig(p))).subscribe({
      next: () => {
        this.isSaving = false;
        this.hasSavedChanges = true;
        this.notificationService.success('All tank configurations saved.');
        this.dialogRef.close(true);
      },
      error: (err) => {
        this.isSaving = false;
        const msg = err?.error?.message || err?.error || 'Failed to save tank configurations.';
        this.notificationService.failure(msg);
      }
    });
  }

  close(): void {
    this.dialogRef.close(this.hasSavedChanges);
  }
}
