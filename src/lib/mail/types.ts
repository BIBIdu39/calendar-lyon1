export interface MailMessage {
  uid: number;
  subject: string;
  from: string;
  fromEmail?: string;
  to?: string;
  dateIso: string;
  seen: boolean;
  snippet: string;
  body: string;
}

export type MailFolder = 'inbox' | 'starred' | 'drafts' | 'sent' | 'trash';

export interface MailDraft {
  id: string;
  to: string;
  subject: string;
  body: string;
  fromAddress?: string;
  mode: 'new' | 'reply' | 'forward';
  updatedAtIso: string;
}
