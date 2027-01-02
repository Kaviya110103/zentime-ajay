import { adminRequest } from './adminApi';
import AsyncStorage from '@react-native-async-storage/async-storage';

let pending: Promise<void> = Promise.resolve();
let logoutInProgress = false;

export function registerAdminPushToken(clientId: number, token: string): Promise<void> {
  if (logoutInProgress) return Promise.resolve();
  const task = pending.catch(() => {}).then(async () => {
    if (logoutInProgress) return;
    await AsyncStorage.setItem('expoPushToken', token);
    await adminRequest(`/api/clients/${clientId}/push-token`, { method: 'POST', body: { token } });
  });
  pending = task;
  return task;
}

export async function unregisterAdminPushToken(clientId: number): Promise<void> {
  logoutInProgress = true;
  try {
    await pending.catch(() => {});
    const token = await AsyncStorage.getItem('expoPushToken');
    if (token) {
      await adminRequest(`/api/clients/${clientId}/push-token`, { method: 'DELETE', body: { token } });
    }
  } finally {
    logoutInProgress = false;
  }
}
