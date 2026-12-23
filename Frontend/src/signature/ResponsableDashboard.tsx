import { useEffect, useState } from 'react';
import { getCurrentUserInfo, getUserRole, hasRole, ROUTES } from '../auth/authService';
import DocumentsAccessibles from '../document/DocumentsAccessible';
import { useParamUrl } from '../hooks/useParamUrl';
import DossiersPanel from '../organisation/DossiersPanel';
import Profile from '../Page/Profil';
import Sidebar from '../Page/Sidebar';
import { getMyUO } from '../services/organisation/UOService';
import { useCompteursSignature } from '../services/signature/SignatureService';
import ASigner from './ASigner';
import MaSignature from './MaSignature';
import Suppleances from './Suppleances';
import '../Style/User/User.css';

type VueResponsable = 'asigner' | 'signature' | 'suppleances' | 'documents' | 'dossiers' | 'profile';
const VUES: readonly VueResponsable[] = ['asigner', 'signature', 'suppleances', 'documents', 'dossiers', 'profile'];

/** Espace de signature : le responsable d'unité, ou son suppléant (quel que soit son rôle) pendant la suppléance. */
function ResponsableDashboard() {
    const userInfo = getCurrentUserInfo();
    const compteurs = useCompteursSignature();
    const responsable = hasRole('RESPONSABLE_UO');
    const [vue, setVue] = useParamUrl<VueResponsable>('vue', 'asigner', VUES);
    const [uoId, setUoId] = useState<number | null>(null);

    useEffect(() => { getMyUO().then(uo => setUoId(uo.id)).catch(() => { /* compte sans unité */ }); }, []);

    const bouton = (v: VueResponsable, libelle: string, nombre = 0) => (
        <div className="main-header">
            <button onClick={() => setVue(v)} className={`sidebar-btn ${vue === v ? 'active-tab' : ''}`}>
                {libelle}{nombre > 0 && <span className="sig-pastille">{nombre}</span>}
            </button>
        </div>
    );

    return (
        <div className="admin-dashboard">
            <div className="admin-body">
                <Sidebar title="RESPONSABLE" onTitleClick={() => setVue('asigner')}>
                    <nav className="sidebar-nav">
                        <div>
                            {bouton('profile', '👤 Mon Profil')}
                            <div className="sidebar-section-label">Signature</div>
                            {bouton('asigner', 'À signer', compteurs?.obligatoires)}
                            {bouton('signature', 'Ma signature')}
                            {responsable && bouton('suppleances', 'Suppléances')}
                            {responsable ? (
                                <>
                                    <div className="sidebar-section-label">Documents</div>
                                    {bouton('documents', 'Documents')}
                                    {bouton('dossiers', 'Dossiers')}
                                </>
                            ) : (
                                <div className="main-header">
                                    <button className="sidebar-btn" onClick={() => window.location.assign(ROUTES[getUserRole() ?? 'USER'])}>
                                        <i className="fa-solid fa-arrow-left" /> Retour à mon espace
                                    </button>
                                </div>
                            )}
                        </div>
                    </nav>
                </Sidebar>
                <div className="main-content">
                    {vue === 'profile' && <Profile userId={userInfo?.id} />}
                    {vue === 'asigner' && <ASigner onMaSignature={() => setVue('signature')} />}
                    {vue === 'signature' && <MaSignature />}
                    {vue === 'suppleances' && responsable && <Suppleances />}
                    {vue === 'documents' && responsable && <DocumentsAccessibles />}
                    {vue === 'dossiers' && responsable && uoId !== null && <DossiersPanel uoId={uoId} canCreate={false} />}
                </div>
            </div>
        </div>
    );
}

export default ResponsableDashboard;
